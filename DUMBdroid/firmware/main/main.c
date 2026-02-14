/*
 * ESP32-S3 BLE Mesh Node
 * ──────────────────────────────────────────────────────────────
 * Compatible with the DUMBdroid Android app.
 *
 * Protocol v3 (matches BleMeshManager.kt serialization):
 *   ID(36) | Timestamp(8) | Urgency(1) |
 *   SenderIdLen(1) | SenderId(N) |
 *   SenderNameLen(1) | SenderName(M) |
 *   Content(rest)
 *
 * Architecture:
 *   - GATT Server: phones connect to us and write messages.
 *   - On each incoming connection we ALSO discover the phone's
 *     GATT service (same UUID) and write back on that same link.
 *   - Scanning + outbound connections for devices that don't
 *     connect to us first.
 *   - Every received message is deduped and relayed to all peers.
 */

#include "driver/usb_serial_jtag.h"
#include "esp_log.h"
#include "esp_nimble_hci.h"
#include "esp_random.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "host/ble_gap.h"
#include "host/ble_hs.h"
#include "host/util/util.h"
#include "nimble/nimble_port.h"
#include "nimble/nimble_port_freertos.h"
#include "nvs_flash.h"
#include "services/gap/ble_svc_gap.h"
#include "services/gatt/ble_svc_gatt.h"
#include <stdio.h>
#include <string.h>

#define TAG "BLE_Mesh"

/* ── UUIDs (same as Android) ─────────────────────────────────── */
static const ble_uuid16_t mesh_svc_uuid16 = BLE_UUID16_INIT(0x180D);
static const ble_uuid16_t mesh_chr_uuid16 = BLE_UUID16_INIT(0x2A37);

static const ble_uuid128_t mesh_svc_uuid128 =
    BLE_UUID128_INIT(0xfb, 0x34, 0x9b, 0x5f, 0x80, 0x00, 0x00, 0x80, 0x00, 0x10,
                     0x00, 0x00, 0x0D, 0x18, 0x00, 0x00);
static const ble_uuid128_t mesh_chr_uuid128 =
    BLE_UUID128_INIT(0xfb, 0x34, 0x9b, 0x5f, 0x80, 0x00, 0x00, 0x80, 0x00, 0x10,
                     0x00, 0x00, 0x37, 0x2A, 0x00, 0x00);

/* ── Peer tracking ───────────────────────────────────────────── */
#define MAX_PEERS 6
typedef struct {
  uint16_t conn_handle;
  uint16_t chr_val_handle; /* remote characteristic to write to */
  bool ready;              /* discovery done, can write */
  bool is_outbound;        /* true = we initiated, false = they connected */
  uint8_t addr[6];         /* peer BLE address for dedup */
} peer_t;

static peer_t peers[MAX_PEERS];
static int peer_count = 0;
static uint16_t server_val_handle; /* our own characteristic handle */
static uint8_t own_addr_type;

static const char *SENDER_ID = "ESP32-NODE";
static const char *SENDER_NAME = "A\xc4\x8cR";

/* ── Dedup cache ─────────────────────────────────────────────── */
#define MSG_ID_LEN 36
#define CACHE_SIZE 64
static char seen_ids[CACHE_SIZE][MSG_ID_LEN + 1];
static int cache_idx = 0;

static bool msg_seen(const char *id) {
  for (int i = 0; i < CACHE_SIZE; i++)
    if (strncmp(seen_ids[i], id, MSG_ID_LEN) == 0)
      return true;
  return false;
}
static void msg_mark(const char *id) {
  strncpy(seen_ids[cache_idx], id, MSG_ID_LEN);
  seen_ids[cache_idx][MSG_ID_LEN] = '\0';
  cache_idx = (cache_idx + 1) % CACHE_SIZE;
}

/* ── Helpers ─────────────────────────────────────────────────── */
static void generate_uuid(char *out) {
  uint8_t r[16];
  for (int i = 0; i < 16; i++)
    r[i] = (uint8_t)(esp_random() & 0xFF);
  r[6] = (r[6] & 0x0F) | 0x40;
  r[8] = (r[8] & 0x3F) | 0x80;
  snprintf(
      out, 37,
      "%02x%02x%02x%02x-%02x%02x-%02x%02x-%02x%02x-%02x%02x%02x%02x%02x%02x",
      r[0], r[1], r[2], r[3], r[4], r[5], r[6], r[7], r[8], r[9], r[10], r[11],
      r[12], r[13], r[14], r[15]);
}

static void write_be64(uint8_t *dst, uint64_t v) {
  for (int i = 7; i >= 0; i--) {
    dst[i] = (uint8_t)(v & 0xFF);
    v >>= 8;
  }
}

/* ── Alert message globals (set via USB serial) ─────────────── */
static char alert_msg[512] =
    "!!KRIZOVE INFO!! STAV: Vypadek proudu v cele SR. "
    "OPRAVA: min. 48h. POMOC: Nemocnice u namesti. "
    "VODA: ZS Majova 10-16h. JIDLO: Market Hlavni (pouze hotovost). "
    "RADIO: 92.6 FM. ZAKAZ VYCHAZENI: 20:00-06:00.";
static char alert_uuid[37];
static uint8_t alert_urgency = 10;

/* Build-time epoch from CMake (regenerated every build via date +%s) */
#include "build_time.h"

static int64_t time_offset;
static bool time_synced = false;

static void init_clock(void) {
  time_offset = BUILD_EPOCH_SEC * 1000LL;
  ESP_LOGI(TAG, "🕐 Build epoch: %lld s → now_ms=%llu",
           (long long)BUILD_EPOCH_SEC, (unsigned long long)(time_offset));
}

/* ── NVS persistence ─────────────────────────────────────────── */
static void nvs_save_config(void) {
  nvs_handle_t h;
  if (nvs_open("mesh_cfg", NVS_READWRITE, &h) == ESP_OK) {
    nvs_set_str(h, "alert_msg", alert_msg);
    nvs_set_i64(h, "time_off", time_offset);
    nvs_set_u8(h, "urgency", alert_urgency);
    nvs_commit(h);
    nvs_close(h);
    ESP_LOGI(TAG, "💾 Config saved to NVS");
  }
}

static void nvs_load_config(void) {
  nvs_handle_t h;
  if (nvs_open("mesh_cfg", NVS_READONLY, &h) == ESP_OK) {
    size_t len = sizeof(alert_msg);
    if (nvs_get_str(h, "alert_msg", alert_msg, &len) == ESP_OK) {
      ESP_LOGI(TAG, "💾 Loaded msg from NVS: %.40s...", alert_msg);
    }
    int64_t saved_time = 0;
    if (nvs_get_i64(h, "time_off", &saved_time) == ESP_OK &&
        saved_time > BUILD_EPOCH_SEC * 1000LL) {
      time_offset = saved_time;
      ESP_LOGI(TAG, "💾 Loaded time from NVS: %lld ms", (long long)time_offset);
    }
    nvs_get_u8(h, "urgency", &alert_urgency);
    nvs_close(h);
  }
}

static uint64_t now_millis(void) {
  return (uint64_t)(time_offset + (int64_t)(esp_timer_get_time() / 1000ULL));
}

static uint64_t read_be64(const uint8_t *p) {
  uint64_t v = 0;
  for (int i = 0; i < 8; i++)
    v = (v << 8) | p[i];
  return v;
}

/* ── Peer management ─────────────────────────────────────────── */
static peer_t *find_peer_by_conn(uint16_t conn_handle) {
  for (int i = 0; i < peer_count; i++)
    if (peers[i].conn_handle == conn_handle)
      return &peers[i];
  return NULL;
}

static peer_t *add_peer(uint16_t conn_handle, bool outbound) {
  if (peer_count >= MAX_PEERS)
    return NULL;
  peer_t *p = &peers[peer_count++];
  memset(p, 0, sizeof(*p));
  p->conn_handle = conn_handle;
  p->is_outbound = outbound;

  struct ble_gap_conn_desc desc;
  if (ble_gap_conn_find(conn_handle, &desc) == 0) {
    memcpy(p->addr, desc.peer_ota_addr.val, 6);
  }
  return p;
}

static void remove_peer(uint16_t conn_handle) {
  for (int i = 0; i < peer_count; i++) {
    if (peers[i].conn_handle == conn_handle) {
      peers[i] = peers[--peer_count];
      return;
    }
  }
}

static bool addr_connected(const ble_addr_t *a) {
  for (int i = 0; i < peer_count; i++) {
    if (memcmp(peers[i].addr, a->val, 6) == 0)
      return true;
  }
  return false;
}

/* ── Write with response (Android requires WRITE, not WRITE_NO_RSP) ── */
static int write_cb(uint16_t conn_handle, const struct ble_gatt_error *error,
                    struct ble_gatt_attr *attr, void *arg) {
  if (error->status == 0)
    ESP_LOGI(TAG, "✅ write OK conn=%d", conn_handle);
  else if (error->status != 14)
    ESP_LOGW(TAG, "❌ write_cb err=%d conn=%d", error->status, conn_handle);
  return 0;
}

static void write_to_peer(peer_t *p, const uint8_t *data, int len) {
  if (!p->ready || p->chr_val_handle == 0)
    return;
  ESP_LOGI(
      TAG,
      "  → writing %dB to conn=%d h=%d addr=%02x:%02x:%02x:%02x:%02x:%02x %s",
      len, p->conn_handle, p->chr_val_handle, p->addr[5], p->addr[4],
      p->addr[3], p->addr[2], p->addr[1], p->addr[0],
      p->is_outbound ? "(outbound)" : "(inbound)");
  int rc = ble_gattc_write_flat(p->conn_handle, p->chr_val_handle, data, len,
                                write_cb, NULL);
  if (rc != 0)
    ESP_LOGW(TAG, "write rc=%d conn=%d", rc, p->conn_handle);
}

static void relay_to_peers(const uint8_t *pkt, int len) {
  ESP_LOGI(TAG, "Relaying %dB to %d peers:", len, peer_count);
  for (int i = 0; i < peer_count; i++)
    write_to_peer(&peers[i], pkt, len);
}

/* ── Build v3 packet ─────────────────────────────────────────── */
static int build_packet(const char *text, uint8_t urgency,
                        const char *forced_uuid, uint8_t *out, size_t out_max) {
  char uuid[37];
  if (forced_uuid) {
    strncpy(uuid, forced_uuid, 36);
    uuid[36] = '\0';
  } else {
    generate_uuid(uuid);
  }
  size_t id_len = strlen(SENDER_ID);
  size_t name_len = strlen(SENDER_NAME);
  size_t txt_len = strlen(text);
  size_t total = 47 + id_len + name_len + txt_len;
  if (total > out_max)
    return -1;

  uint8_t *p = out;
  memcpy(p, uuid, 36);
  p += 36;
  write_be64(p, now_millis());
  p += 8;
  *p++ = urgency;
  *p++ = (uint8_t)id_len;
  memcpy(p, SENDER_ID, id_len);
  p += id_len;
  *p++ = (uint8_t)name_len;
  memcpy(p, SENDER_NAME, name_len);
  p += name_len;
  memcpy(p, text, txt_len);
  p += txt_len;
  return (int)(p - out);
}

/* ── Parse incoming packet ───────────────────────────────────── */
static void handle_incoming(const uint8_t *buf, uint16_t len) {
  if (len < 37)
    return;

  char msg_id[37];
  memcpy(msg_id, buf, 36);
  msg_id[36] = '\0';
  if (msg_seen(msg_id))
    return;
  msg_mark(msg_id);

  int urgency = 0;
  size_t pos = 36;
  if (len >= 46) {
    /* Extract timestamp and sync clock if valid */
    uint64_t ts = read_be64(buf + pos);
    pos += 8;
    urgency = buf[pos++];
    if (ts > 1577836800000ULL && ts < 2000000000000ULL && ts > now_millis()) {
      /* Sync disabled to prevent jumping to incorrect future timestamps from
       * peers */
      /* time_offset = (int64_t)ts - (int64_t)(esp_timer_get_time() / 1000ULL);
       */
      /* time_synced = true; */
      ESP_LOGI(TAG, "⏰ Ignored peer timestamp %llu (using build time)",
               (unsigned long long)ts);
    }
  }

  uint8_t sid_len = (pos < len) ? buf[pos++] : 0;
  char sender_id[65] = {0};
  if (sid_len > 64)
    sid_len = 64;
  if (pos + sid_len <= len) {
    memcpy(sender_id, buf + pos, sid_len);
    pos += sid_len;
  }

  char sender_name[65] = {0};
  if (pos < len) {
    uint8_t sn_len = buf[pos++];
    if (sn_len <= 64 && pos + sn_len <= len) {
      memcpy(sender_name, buf + pos, sn_len);
      pos += sn_len;
    }
  }

  int c_len = (int)len - (int)pos;
  char content[256] = {0};
  if (c_len > 0 && c_len < (int)sizeof(content))
    memcpy(content, buf + pos, c_len);

  ESP_LOGI(TAG, "📩 [%s] urg=%d: %s", sender_name[0] ? sender_name : sender_id,
           urgency, content);

  relay_to_peers(buf, len);
}

/* ── Forward declarations ────────────────────────────────────── */
static void start_advertising(void);
static void start_scanning(void);
static void discover_peer_service(uint16_t conn_handle);

/* ── GATT Server callback (phones write to us) ──────────────── */
static int gatt_access_cb(uint16_t conn_h, uint16_t attr_h,
                          struct ble_gatt_access_ctxt *ctxt, void *arg) {
  if (ctxt->op == BLE_GATT_ACCESS_OP_WRITE_CHR) {
    uint16_t len = OS_MBUF_PKTLEN(ctxt->om);
    uint8_t buf[512];
    if (len > sizeof(buf))
      len = sizeof(buf);
    os_mbuf_copydata(ctxt->om, 0, len, buf);
    handle_incoming(buf, len);
  }
  return 0;
}

static const struct ble_gatt_svc_def gatt_svcs[] = {
    {.type = BLE_GATT_SVC_TYPE_PRIMARY,
     .uuid = &mesh_svc_uuid128.u,
     .characteristics =
         (struct ble_gatt_chr_def[]){
             {
                 .uuid = &mesh_chr_uuid128.u,
                 .access_cb = gatt_access_cb,
                 .flags = BLE_GATT_CHR_F_READ | BLE_GATT_CHR_F_WRITE |
                          BLE_GATT_CHR_F_WRITE_NO_RSP,
                 .val_handle = &server_val_handle,
             },
             {0},
         }},
    {0},
};

/* ── Service discovery on a connection ───────────────────────── */
static int on_chr_disc(uint16_t ch, const struct ble_gatt_error *e,
                       const struct ble_gatt_chr *chr, void *arg) {
  if (e->status == 0 && chr) {
    /* Match either 16-bit or 128-bit form */
    if (ble_uuid_cmp(&chr->uuid.u, &mesh_chr_uuid16.u) == 0 ||
        ble_uuid_cmp(&chr->uuid.u, &mesh_chr_uuid128.u) == 0) {
      peer_t *p = find_peer_by_conn(ch);
      if (p) {
        p->chr_val_handle = chr->val_handle;
        p->ready = true;
        ESP_LOGI(TAG, "✅ chr h=%d on conn=%d → ready", chr->val_handle, ch);
      }
    }
  }
  return 0;
}

static int on_svc_disc(uint16_t ch, const struct ble_gatt_error *e,
                       const struct ble_gatt_svc *svc, void *arg) {
  if (e->status == 0 && svc) {
    ESP_LOGI(TAG, "✅ svc found on conn=%d, discovering chrs...", ch);
    ble_gattc_disc_all_chrs(ch, svc->start_handle, svc->end_handle, on_chr_disc,
                            NULL);
  }
  if (e->status == BLE_HS_EDONE) {
    peer_t *p = find_peer_by_conn(ch);
    if (p && !p->ready) {
      ESP_LOGW(TAG, "svc disc done, chr not found on conn=%d", ch);
    }
  }
  return 0;
}

static void discover_peer_service(uint16_t conn_handle) {
  ESP_LOGI(TAG, "🔍 Discovering svc on conn=%d...", conn_handle);
  int rc = ble_gattc_disc_svc_by_uuid(conn_handle, &mesh_svc_uuid16.u,
                                      on_svc_disc, NULL);
  if (rc != 0) {
    /* Try 128-bit UUID */
    rc = ble_gattc_disc_svc_by_uuid(conn_handle, &mesh_svc_uuid128.u,
                                    on_svc_disc, NULL);
  }
  if (rc != 0)
    ESP_LOGW(TAG, "disc_svc rc=%d conn=%d", rc, conn_handle);
}

/* ── MTU exchange callback — triggers service discovery ──────── */
static int on_mtu_cb(uint16_t conn_handle, const struct ble_gatt_error *error,
                     uint16_t mtu, void *arg) {
  ESP_LOGI(TAG, "MTU exchanged conn=%d mtu=%d status=%d", conn_handle, mtu,
           error ? error->status : -1);
  /* Now that MTU is negotiated, discover the remote's service */
  discover_peer_service(conn_handle);
  return 0;
}

/* ── Unified GAP event handler ───────────────────────────────── */
static int gap_event(struct ble_gap_event *e, void *arg);

/* ── Advertising ─────────────────────────────────────────────── */
static void start_advertising(void) {
  struct ble_hs_adv_fields f = {0};
  f.flags = BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP;
  f.uuids16 = (ble_uuid16_t[]){mesh_svc_uuid16};
  f.num_uuids16 = 1;
  f.uuids16_is_complete = 1;
  ble_gap_adv_set_fields(&f);

  struct ble_hs_adv_fields rsp = {0};
  rsp.name = (uint8_t *)ble_svc_gap_device_name();
  rsp.name_len = strlen(ble_svc_gap_device_name());
  rsp.name_is_complete = 1;
  ble_gap_adv_rsp_set_fields(&rsp);

  struct ble_gap_adv_params ap = {0};
  ap.conn_mode = BLE_GAP_CONN_MODE_UND;
  ap.disc_mode = BLE_GAP_DISC_MODE_GEN;

  int rc = ble_gap_adv_start(own_addr_type, NULL, BLE_HS_FOREVER, &ap,
                             gap_event, NULL);
  if (rc && rc != BLE_HS_EALREADY)
    ESP_LOGE(TAG, "adv rc=%d", rc);
}

/* ── Scanning ────────────────────────────────────────────────── */
static bool has_mesh_svc(const struct ble_hs_adv_fields *f) {
  for (int i = 0; i < f->num_uuids16; i++)
    if (ble_uuid_cmp(&f->uuids16[i].u, &mesh_svc_uuid16.u) == 0)
      return true;
  for (int i = 0; i < f->num_uuids128; i++)
    if (ble_uuid_cmp(&f->uuids128[i].u, &mesh_svc_uuid128.u) == 0)
      return true;
  return false;
}

static void start_scanning(void) {
  struct ble_gap_disc_params dp = {0};
  dp.filter_duplicates = 1;
  dp.passive = 0;
  int rc = ble_gap_disc(own_addr_type, 8000, &dp, gap_event, NULL);
  if (rc && rc != BLE_HS_EALREADY)
    ESP_LOGE(TAG, "scan rc=%d", rc);
}

/* ── Unified GAP handler ─────────────────────────────────────── */
static int gap_event(struct ble_gap_event *e, void *arg) {
  switch (e->type) {

  /* ---- A device discovered during scanning ---- */
  case BLE_GAP_EVENT_DISC: {
    struct ble_hs_adv_fields f;
    if (ble_hs_adv_parse_fields(&f, e->disc.data, e->disc.length_data))
      break;
    if (!has_mesh_svc(&f))
      break;
    if (addr_connected(&e->disc.addr))
      break;

    ESP_LOGI(TAG, "🎯 Found mesh peer, connecting...");
    ble_gap_disc_cancel();
    ble_gap_connect(own_addr_type, &e->disc.addr, 10000, NULL, gap_event, NULL);
    break;
  }

  /* ---- Connection established (either direction) ---- */
  case BLE_GAP_EVENT_CONNECT: {
    if (e->connect.status != 0) {
      ESP_LOGW(TAG, "Connect failed status=%d", e->connect.status);
      start_advertising();
      start_scanning();
      break;
    }

    uint16_t ch = e->connect.conn_handle;
    struct ble_gap_conn_desc desc;
    ble_gap_conn_find(ch, &desc);
    bool we_are_central = (desc.role == BLE_GAP_ROLE_MASTER);

    ESP_LOGI(TAG, "🔗 conn=%d role=%s addr=%02x:%02x:%02x:%02x:%02x:%02x", ch,
             we_are_central ? "central" : "peripheral",
             desc.peer_ota_addr.val[5], desc.peer_ota_addr.val[4],
             desc.peer_ota_addr.val[3], desc.peer_ota_addr.val[2],
             desc.peer_ota_addr.val[1], desc.peer_ota_addr.val[0]);

    if (!addr_connected(&desc.peer_ota_addr)) {
      peer_t *p = add_peer(ch, we_are_central);
      if (p) {
        /* Request larger MTU — discovery will be triggered from
           the MTU callback (on_mtu_cb) or from BLE_GAP_EVENT_MTU */
        ble_att_set_preferred_mtu(512);
        int rc = ble_gattc_exchange_mtu(ch, on_mtu_cb, NULL);
        if (rc != 0) {
          ESP_LOGW(TAG, "exchange_mtu rc=%d, discovering directly", rc);
          discover_peer_service(ch);
        }
      }
    } else {
      ESP_LOGI(TAG, "Duplicate addr, terminating conn=%d", ch);
      ble_gap_terminate(ch, BLE_ERR_REM_USER_CONN_TERM);
    }

    start_advertising();
    start_scanning();
    break;
  }

  /* ---- Disconnection ---- */
  case BLE_GAP_EVENT_DISCONNECT: {
    uint16_t ch = e->disconnect.conn.conn_handle;
    ESP_LOGW(TAG, "❌ disc conn=%d reason=%d", ch, e->disconnect.reason);
    remove_peer(ch);
    start_advertising();
    vTaskDelay(pdMS_TO_TICKS(1000));
    start_scanning();
    break;
  }

  /* ---- Scan complete ---- */
  case BLE_GAP_EVENT_DISC_COMPLETE:
    vTaskDelay(pdMS_TO_TICKS(3000));
    start_scanning();
    break;

  default:
    break;
  }
  return 0;
}

/* ── USB Serial command handler ─────────────────────────────── */
static void handle_serial_cmd(const char *cmd) {
  if (strncmp(cmd, "TIME ", 5) == 0) {
    int64_t epoch_ms = 0;
    const char *p = cmd + 5;
    while (*p >= '0' && *p <= '9') {
      epoch_ms = epoch_ms * 10 + (*p - '0');
      p++;
    }
    if (epoch_ms > 1577836800000LL) {
      time_offset = epoch_ms - (int64_t)(esp_timer_get_time() / 1000ULL);
      ESP_LOGI(TAG, "⏰ Time set via USB: %lld ms (now=%llu)",
               (long long)epoch_ms, (unsigned long long)now_millis());
      nvs_save_config();
    }
  } else if (strncmp(cmd, "MSG ", 4) == 0) {
    strncpy(alert_msg, cmd + 4, sizeof(alert_msg) - 1);
    alert_msg[sizeof(alert_msg) - 1] = '\0';
    // Generate new UUID for new message content
    generate_uuid(alert_uuid);
    ESP_LOGI(TAG, "📝 Message set via USB: %.60s... (UUID=%s)", alert_msg,
             alert_uuid);
    nvs_save_config();
  } else if (strncmp(cmd, "URG ", 4) == 0) {
    alert_urgency = (uint8_t)atoi(cmd + 4);
    ESP_LOGI(TAG, "🔴 Urgency set to %d", alert_urgency);
    nvs_save_config();
  } else if (strcmp(cmd, "STATUS") == 0) {
    ESP_LOGI(TAG, "📊 Status: peers=%d msg=%.40s... urg=%d time=%llu",
             peer_count, alert_msg, alert_urgency,
             (unsigned long long)now_millis());
  } else {
    ESP_LOGW(TAG, "❓ Unknown command: %s", cmd);
    ESP_LOGI(TAG,
             "Commands: TIME <epoch_ms> | MSG <text> | URG <0-255> | STATUS");
  }
}

static void serial_cmd_task(void *arg) {
  usb_serial_jtag_driver_config_t cfg = {
      .rx_buffer_size = 1024,
      .tx_buffer_size = 1024,
  };
  ESP_ERROR_CHECK(usb_serial_jtag_driver_install(&cfg));
  ESP_LOGI(TAG, "🔌 USB Serial command interface ready");
  ESP_LOGI(TAG,
           "   Commands: TIME <epoch_ms> | MSG <text> | URG <0-255> | STATUS");

  char line[512];
  int pos = 0;

  while (1) {
    uint8_t ch;
    int len = usb_serial_jtag_read_bytes(&ch, 1, pdMS_TO_TICKS(100));
    if (len > 0) {
      if (ch == '\n' || ch == '\r') {
        if (pos > 0) {
          line[pos] = '\0';
          handle_serial_cmd(line);
          pos = 0;
        }
      } else if (pos < (int)sizeof(line) - 1) {
        line[pos++] = (char)ch;
      }
    }
  }
}

/* ── Periodic alert broadcast ────────────────────────────────── */
static void send_task(void *arg) {
  // Generate initial UUID at boot
  generate_uuid(alert_uuid);
  ESP_LOGI(TAG, "🚨 Alert UUID for this boot: %s", alert_uuid);

  vTaskDelay(pdMS_TO_TICKS(5000));

  while (1) {
    int ready = 0;
    for (int i = 0; i < peer_count; i++)
      if (peers[i].ready)
        ready++;

    if (ready > 0) {
      uint8_t pkt[512];
      int len =
          build_packet(alert_msg, alert_urgency, alert_uuid, pkt, sizeof(pkt));
      if (len > 0) {
        ESP_LOGI(TAG, "📤 Alert → %d peers (ts=%llu)", ready,
                 (unsigned long long)now_millis());
        relay_to_peers(pkt, len);
      }
    } else {
      ESP_LOGI(TAG, "⏳ peers=%d ready=%d", peer_count, ready);
    }
    vTaskDelay(pdMS_TO_TICKS(5000));
  }
}

/* ── Init ────────────────────────────────────────────────────── */
static void on_sync(void) {
  ble_hs_id_infer_auto(0, &own_addr_type);
  ble_svc_gap_device_name_set("ESP32-MESH");

  /* Log our BLE address */
  uint8_t addr[6];
  int rc = ble_hs_id_copy_addr(own_addr_type, addr, NULL);
  if (rc == 0) {
    ESP_LOGI(TAG, "📟 My BLE address: %02X:%02X:%02X:%02X:%02X:%02X (type=%d)",
             addr[5], addr[4], addr[3], addr[2], addr[1], addr[0],
             own_addr_type);
  }

  start_advertising();
  start_scanning();
  ESP_LOGI(TAG, "🚀 Synced — advertising + scanning");
}

static void host_task(void *p) {
  nimble_port_run();
  nimble_port_freertos_deinit();
}

void app_main(void) {
  init_clock();
  nvs_flash_init();
  nvs_load_config();
  nimble_port_init();
  ble_svc_gap_init();
  ble_svc_gatt_init();
  ble_gatts_count_cfg(gatt_svcs);
  ble_gatts_add_svcs(gatt_svcs);
  ble_hs_cfg.sync_cb = on_sync;
  nimble_port_freertos_init(host_task);
  xTaskCreate(send_task, "mesh_tx", 4096, NULL, 5, NULL);
  xTaskCreate(serial_cmd_task, "usb_cmd", 4096, NULL, 3, NULL);
}
