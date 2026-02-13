#include <stdio.h>
#include <string.h>
#include "esp_log.h"
#include "esp_random.h"
#include "nvs_flash.h"
#include "esp_nimble_hci.h"
#include "nimble/nimble_port.h"
#include "nimble/nimble_port_freertos.h"
#include "host/ble_hs.h"
#include "host/util/util.h"
#include "host/ble_gap.h"
#include "services/gap/ble_svc_gap.h"
#include "services/gatt/ble_svc_gatt.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"

#define TAG "BLE_Mesh"

// ─── UUIDs (must match Android app) ────────────────────────────
// Service: 0x180D (Heart Rate - standard 16-bit UUID)
// Char:    0x2A37 (Heart Rate Measurement - standard 16-bit UUID)
// Android advertises these as 16-bit UUIDs, so we use both forms.
static const ble_uuid16_t mesh_svc_uuid16 = BLE_UUID16_INIT(0x180D);
static const ble_uuid16_t mesh_chr_uuid16 = BLE_UUID16_INIT(0x2A37);

// 128-bit versions (for GATT service registration)
static const ble_uuid128_t mesh_svc_uuid =
    BLE_UUID128_INIT(0xfb, 0x34, 0x9b, 0x5f, 0x80, 0x00, 0x00, 0x80,
                     0x00, 0x10, 0x00, 0x00, 0x0D, 0x18, 0x00, 0x00);

static const ble_uuid128_t mesh_chr_uuid =
    BLE_UUID128_INIT(0xfb, 0x34, 0x9b, 0x5f, 0x80, 0x00, 0x00, 0x80,
                     0x00, 0x10, 0x00, 0x00, 0x37, 0x2A, 0x00, 0x00);

// ─── State ─────────────────────────────────────────────────────
static uint16_t server_conn_handle = BLE_HS_CONN_HANDLE_NONE;
static uint16_t server_val_handle;
static uint8_t own_addr_type;

// Client-side state (when we connect to the Android app's GATT server)
#define MAX_PEERS 4
typedef struct {
    uint16_t conn_handle;
    uint16_t chr_val_handle; // discovered characteristic handle on remote
    bool ready;              // services discovered + chr found
} peer_t;
static peer_t peers[MAX_PEERS];
static int peer_count = 0;

static const char *SENDER_ID = "ESP32-NODE";

// ─── Simple UUID generator (pseudo-random) ─────────────────────
static void generate_uuid_str(char *out) {
    // Format: xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx
    uint8_t raw[16];
    for (int i = 0; i < 16; i++) raw[i] = (uint8_t)(esp_random() & 0xFF);
    raw[6] = (raw[6] & 0x0F) | 0x40; // version 4
    raw[8] = (raw[8] & 0x3F) | 0x80; // variant
    snprintf(out, 37,
        "%02x%02x%02x%02x-%02x%02x-%02x%02x-%02x%02x-%02x%02x%02x%02x%02x%02x",
        raw[0],raw[1],raw[2],raw[3], raw[4],raw[5], raw[6],raw[7],
        raw[8],raw[9], raw[10],raw[11],raw[12],raw[13],raw[14],raw[15]);
}

// ─── Serialize a message in the Android app's format ───────────
// Format: ID(36 bytes) | SenderLen(1 byte) | Sender(N bytes) | Content(M bytes)
static int build_mesh_packet(const char *content, uint8_t *out, size_t out_max) {
    char uuid[37];
    generate_uuid_str(uuid);

    size_t sender_len = strlen(SENDER_ID);
    size_t content_len = strlen(content);
    size_t total = 36 + 1 + sender_len + content_len;

    if (total > out_max) return -1;

    memcpy(out, uuid, 36);                    // ID (36 bytes)
    out[36] = (uint8_t)sender_len;            // SenderLen (1 byte)
    memcpy(out + 37, SENDER_ID, sender_len);  // Sender
    memcpy(out + 37 + sender_len, content, content_len); // Content
    return (int)total;
}

// ─── GATT Server (receives writes from Android app) ────────────
static int gatt_access_cb(uint16_t conn_h, uint16_t attr_handle,
                           struct ble_gatt_access_ctxt *ctxt, void *arg)
{
    if (ctxt->op == BLE_GATT_ACCESS_OP_WRITE_CHR) {
        uint16_t len = OS_MBUF_PKTLEN(ctxt->om);
        uint8_t buf[512];
        if (len > sizeof(buf)) len = sizeof(buf);
        os_mbuf_copydata(ctxt->om, 0, len, buf);

        // Parse using the same format
        if (len > 37) {
            char msg_id[37];
            memcpy(msg_id, buf, 36);
            msg_id[36] = '\0';

            uint8_t sender_len = buf[36];
            if (37 + sender_len <= len) {
                char sender[64] = {0};
                memcpy(sender, buf + 37, sender_len > 63 ? 63 : sender_len);

                int content_offset = 37 + sender_len;
                int content_len = len - content_offset;
                char content[256] = {0};
                if (content_len > 0 && content_len < (int)sizeof(content)) {
                    memcpy(content, buf + content_offset, content_len);
                }
                ESP_LOGI(TAG, "📩 MSG from [%s]: %s (id=%s)", sender, content, msg_id);
            }
        } else {
            // Short/raw message
            buf[len] = '\0';
            ESP_LOGI(TAG, "📩 Raw data (%d bytes): %s", len, (char*)buf);
        }
    }
    return 0;
}

static const struct ble_gatt_svc_def gatt_svr_svcs[] = {
    {
        .type = BLE_GATT_SVC_TYPE_PRIMARY,
        .uuid = &mesh_svc_uuid.u,
        .characteristics = (struct ble_gatt_chr_def[]) {
            {
                .uuid = &mesh_chr_uuid.u,
                .access_cb = gatt_access_cb,
                .flags = BLE_GATT_CHR_F_READ | BLE_GATT_CHR_F_WRITE | BLE_GATT_CHR_F_WRITE_NO_RSP,
                .val_handle = &server_val_handle,
            },
            { 0 },
        }
    },
    { 0 },
};

// ─── Forward declarations ──────────────────────────────────────
static int ble_gap_event_server(struct ble_gap_event *event, void *arg);
static int ble_gap_event_client(struct ble_gap_event *event, void *arg);
static void start_advertising(void);
static void start_scanning(void);

// ─── Advertising (so Android app can find us) ──────────────────
static void start_advertising(void) {
    struct ble_gap_adv_params adv_params = {0};
    adv_params.conn_mode = BLE_GAP_CONN_MODE_UND;
    adv_params.disc_mode = BLE_GAP_DISC_MODE_GEN;

    // Set advertising data with 16-bit service UUID (matches how Android advertises)
    struct ble_hs_adv_fields fields = {0};
    fields.flags = BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP;
    fields.uuids16 = (ble_uuid16_t[]){ mesh_svc_uuid16 };
    fields.num_uuids16 = 1;
    fields.uuids16_is_complete = 1;

    ble_gap_adv_set_fields(&fields);

    // Put device name in scan response data
    struct ble_hs_adv_fields rsp_fields = {0};
    rsp_fields.name = (uint8_t *)ble_svc_gap_device_name();
    rsp_fields.name_len = strlen(ble_svc_gap_device_name());
    rsp_fields.name_is_complete = 1;
    ble_gap_adv_rsp_set_fields(&rsp_fields);

    int rc = ble_gap_adv_start(own_addr_type, NULL, BLE_HS_FOREVER,
                                &adv_params, ble_gap_event_server, NULL);
    if (rc != 0) {
        ESP_LOGE(TAG, "Adv start failed; rc=%d", rc);
    } else {
        ESP_LOGI(TAG, "✅ Advertising started");
    }
}

// ─── Scanning (to find Android app's GATT server) ──────────────
static void start_scanning(void) {
    struct ble_gap_disc_params disc_params = {0};
    disc_params.filter_duplicates = 1;
    disc_params.passive = 0;  // active scan
    disc_params.itvl = 0;     // defaults
    disc_params.window = 0;

    int rc = ble_gap_disc(own_addr_type, 10000, &disc_params,
                          ble_gap_event_client, NULL);
    if (rc != 0) {
        ESP_LOGE(TAG, "Scan start failed; rc=%d", rc);
    } else {
        ESP_LOGI(TAG, "🔍 Scanning started...");
    }
}

// ─── Check if scan result has our mesh service UUID ────────────
static bool has_mesh_service(const struct ble_hs_adv_fields *fields) {
    // Check 16-bit UUIDs (Android typically advertises standard UUIDs as 16-bit)
    for (int i = 0; i < fields->num_uuids16; i++) {
        if (ble_uuid_cmp(&fields->uuids16[i].u, &mesh_svc_uuid16.u) == 0) {
            return true;
        }
    }
    // Also check 128-bit UUIDs (in case another ESP32 advertises as 128-bit)
    for (int i = 0; i < fields->num_uuids128; i++) {
        if (ble_uuid_cmp(&fields->uuids128[i].u, &mesh_svc_uuid.u) == 0) {
            return true;
        }
    }
    return false;
}

// ─── Check if already connected to this address ────────────────
static bool already_connected(const ble_addr_t *addr) {
    for (int i = 0; i < peer_count; i++) {
        struct ble_gap_conn_desc desc;
        if (ble_gap_conn_find(peers[i].conn_handle, &desc) == 0) {
            if (memcmp(&desc.peer_ota_addr, addr, sizeof(ble_addr_t)) == 0) {
                return true;
            }
        }
    }
    return false;
}

// ─── GATT client: discover services on remote ──────────────────
static int on_chr_discovered(uint16_t conn_handle,
                             const struct ble_gatt_error *error,
                             const struct ble_gatt_chr *chr, void *arg);
static int on_svc_discovered(uint16_t conn_handle,
                             const struct ble_gatt_error *error,
                             const struct ble_gatt_svc *service, void *arg) {
    if (error->status == 0 && service != NULL) {
        ESP_LOGI(TAG, "Service found on conn=%d, discovering chars...", conn_handle);
        ble_gattc_disc_all_chrs(conn_handle,
                                service->start_handle, service->end_handle,
                                on_chr_discovered, NULL);
    } else if (error->status == BLE_HS_EDONE) {
        ESP_LOGI(TAG, "Service discovery done on conn=%d", conn_handle);
    }
    return 0;
}

static int on_chr_discovered(uint16_t conn_handle,
                             const struct ble_gatt_error *error,
                             const struct ble_gatt_chr *chr, void *arg) {
    if (error->status == 0 && chr != NULL) {
        if (ble_uuid_cmp(&chr->uuid.u, &mesh_chr_uuid16.u) == 0 ||
            ble_uuid_cmp(&chr->uuid.u, &mesh_chr_uuid.u) == 0) {
            ESP_LOGI(TAG, "✅ Mesh characteristic found! handle=%d", chr->val_handle);
            for (int i = 0; i < peer_count; i++) {
                if (peers[i].conn_handle == conn_handle) {
                    peers[i].chr_val_handle = chr->val_handle;
                    peers[i].ready = true;
                    break;
                }
            }
        }
    }
    return 0;
}

// ─── GAP event handler for CLIENT connections (scan + connect) ─
static int ble_gap_event_client(struct ble_gap_event *event, void *arg) {
    switch (event->type) {
    case BLE_GAP_EVENT_DISC: {
        // Check if this device advertises our mesh service
        struct ble_hs_adv_fields fields;
        int rc = ble_hs_adv_parse_fields(&fields, event->disc.data,
                                          event->disc.length_data);
        if (rc != 0) break;

        if (has_mesh_service(&fields) && !already_connected(&event->disc.addr)) {
            ESP_LOGI(TAG, "🎯 Found mesh peer! Connecting...");
            ble_gap_disc_cancel(); // stop scanning before connecting
            ble_gap_connect(own_addr_type, &event->disc.addr, 10000,
                            NULL, ble_gap_event_client, NULL);
        }
        break;
    }
    case BLE_GAP_EVENT_CONNECT: {
        if (event->connect.status == 0) {
            uint16_t ch = event->connect.conn_handle;
            ESP_LOGI(TAG, "🔗 Connected as client; conn=%d", ch);
            if (peer_count < MAX_PEERS) {
                peers[peer_count].conn_handle = ch;
                peers[peer_count].chr_val_handle = 0;
                peers[peer_count].ready = false;
                peer_count++;
            }
            // Discover services (try 16-bit UUID first, as Android uses it)
            ble_gattc_disc_svc_by_uuid(ch, &mesh_svc_uuid16.u,
                                        on_svc_discovered, NULL);
        } else {
            ESP_LOGW(TAG, "Client connect failed; status=%d", event->connect.status);
        }
        // restart scanning for more peers
        vTaskDelay(pdMS_TO_TICKS(1000));
        start_scanning();
        break;
    }
    case BLE_GAP_EVENT_DISCONNECT: {
        uint16_t ch = event->disconnect.conn.conn_handle;
        ESP_LOGW(TAG, "Client disconnected; conn=%d", ch);
        // Remove from peers
        for (int i = 0; i < peer_count; i++) {
            if (peers[i].conn_handle == ch) {
                peers[i] = peers[peer_count - 1];
                peer_count--;
                break;
            }
        }
        // restart scanning
        vTaskDelay(pdMS_TO_TICKS(1000));
        start_scanning();
        break;
    }
    case BLE_GAP_EVENT_DISC_COMPLETE:
        ESP_LOGI(TAG, "Scan complete, restarting...");
        vTaskDelay(pdMS_TO_TICKS(2000));
        start_scanning();
        break;
    default:
        break;
    }
    return 0;
}

// ─── GAP event handler for SERVER connections (advertising) ────
static int ble_gap_event_server(struct ble_gap_event *event, void *arg) {
    switch (event->type) {
    case BLE_GAP_EVENT_CONNECT:
        if (event->connect.status == 0) {
            server_conn_handle = event->connect.conn_handle;
            ESP_LOGI(TAG, "📱 App connected to our server; conn=%d", server_conn_handle);
        }
        // Restart advertising for more connections
        start_advertising();
        break;
    case BLE_GAP_EVENT_DISCONNECT:
        ESP_LOGW(TAG, "📱 App disconnected from server");
        server_conn_handle = BLE_HS_CONN_HANDLE_NONE;
        start_advertising();
        break;
    default:
        break;
    }
    return 0;
}

// ─── Write a mesh packet to a peer's GATT server ──────────────
static void write_to_peer(peer_t *peer, const uint8_t *data, int len) {
    if (!peer->ready || peer->chr_val_handle == 0) return;

    struct os_mbuf *om = ble_hs_mbuf_from_flat(data, len);
    if (om == NULL) {
        ESP_LOGE(TAG, "Failed to allocate mbuf for write");
        return;
    }

    int rc = ble_gattc_write_no_rsp_flat(peer->conn_handle,
                                          peer->chr_val_handle,
                                          data, len);
    if (rc != 0) {
        ESP_LOGW(TAG, "Write to peer failed; rc=%d", rc);
    }
}

// ─── Task: periodically send messages to connected peers ───────
static void mesh_send_task(void *arg) {
    int counter = 0;
    vTaskDelay(pdMS_TO_TICKS(5000)); // Wait for connections to establish

    while (1) {
        if (peer_count > 0) {
            char content[64];
            snprintf(content, sizeof(content), "Hello from ESP32! #%d", counter++);

            uint8_t packet[256];
            int pkt_len = build_mesh_packet(content, packet, sizeof(packet));

            if (pkt_len > 0) {
                ESP_LOGI(TAG, "📤 Sending: %s (to %d peers)", content, peer_count);
                for (int i = 0; i < peer_count; i++) {
                    write_to_peer(&peers[i], packet, pkt_len);
                }
            }
        } else {
            ESP_LOGI(TAG, "⏳ No peers connected yet...");
        }
        vTaskDelay(pdMS_TO_TICKS(5000)); // Send every 5 seconds
    }
}

// ─── NimBLE sync callback ──────────────────────────────────────
static void ble_app_on_sync(void) {
    int rc = ble_hs_id_infer_auto(0, &own_addr_type);
    if (rc != 0) {
        ESP_LOGE(TAG, "Error determining address type; rc=%d", rc);
        return;
    }

    ble_svc_gap_device_name_set("ESP32-MESH");

    // Start both server (advertising) and client (scanning)
    start_advertising();
    start_scanning();
}

static void host_task(void *param) {
    nimble_port_run();
    nimble_port_freertos_deinit();
}

// ─── Main ──────────────────────────────────────────────────────
void app_main(void) {
    nvs_flash_init();

    nimble_port_init();
    ble_svc_gap_init();
    ble_svc_gatt_init();

    ble_gatts_count_cfg(gatt_svr_svcs);
    ble_gatts_add_svcs(gatt_svr_svcs);

    ble_hs_cfg.sync_cb = ble_app_on_sync;

    nimble_port_freertos_init(host_task);

    // Start the periodic message sender
    xTaskCreate(mesh_send_task, "mesh_send", 4096, NULL, 5, NULL);

    ESP_LOGI(TAG, "🚀 ESP32 Mesh Node started!");
}
