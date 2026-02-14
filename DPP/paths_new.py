import networkx as nx
import numpy as np
from shapely.geometry import LineString

# --- CONFIGURATION ---
BROADCAST_RADIUS = 50.0  # Meters: Effective range to "clean" the street
COMM_RADIUS = 200.0  # Meters: Max range for Drone-to-Drone/Van link
DRONE_SPEED = 5.0  # m/s
BATTERY_LIFE = 600.0  # Seconds
N_DRONES = 20


class DUMBASS_Simulation:
    def __init__(self, nav_graph, user_area_bounds, van_path_coords):
        self.graph = nav_graph
        self.bounds = user_area_bounds
        self.van_path = LineString(van_path_coords)
        self.van_speed = 3.0  # m/s
        self.time = 0
        self.van_speed = 2.0
        self.time = 0

        # 1. Heatmap Setup
        self.resolution = 5.0
        self.cols = int((self.bounds[2] - self.bounds[0]) / self.resolution)
        self.rows = int((self.bounds[3] - self.bounds[1]) / self.resolution)
        self.heatmap = np.zeros((self.rows, self.cols))

        # 2. SEED THE STREETS (Masking)
        for node in self.graph.nodes:
            r, c = self.world_to_grid(node[0], node[1])
            if 0 <= r < self.rows and 0 <= c < self.cols:
                self.heatmap[r, c] = 1.0

        # Create Boolean Mask for faster lookups
        self.street_mask = self.heatmap == 1.0

        # 3. Initialize Drones
        self.drones = []
        for i in range(N_DRONES):  # Start with 3 Drones
            self.drones.append(
                {
                    "id": i,
                    "pos": van_path_coords[0],
                    "battery": BATTERY_LIFE,
                    "state": "COVERING",
                }
            )

    def get_van_pos(self, t):
        # Interpolate van position along the line based on speed * time
        distance = self.van_speed * t
        if distance > self.van_path.length:
            return self.van_path.coords[-1]  # Stopped at end

        # Shapely interpolate
        p = self.van_path.interpolate(distance)
        return (p.x, p.y)

    def plan_drone_moves(self):
        current_van_pos = self.get_van_pos(self.time)

        # 1. Build Global Graph (Snapshot)
        G_global = nx.Graph()
        G_global.add_node("van", pos=current_van_pos)
        for d in self.drones:
            G_global.add_node(d["id"], pos=d["pos"])

        # Add edges (COMM_RADIUS = 200m)
        nodes = list(G_global.nodes(data=True))
        for i in range(len(nodes)):
            for j in range(i + 1, len(nodes)):
                n1, d1 = nodes[i]
                n2, d2 = nodes[j]
                if (
                    np.linalg.norm(np.array(d1["pos"]) - np.array(d2["pos"]))
                    <= COMM_RADIUS
                ):
                    G_global.add_edge(n1, n2)

        # 2. Iterate Drones
        for drone in self.drones:
            # --- BATTERY SAFETY (Standard) ---
            dist_to_van = np.linalg.norm(
                np.array(drone["pos"]) - np.array(current_van_pos)
            )
            if drone["battery"] < (dist_to_van / DRONE_SPEED) * 1.3:
                drone["state"] = "RETURNING"


            if drone["state"] == "IDLE":
                drone["pos"] = self.get_van_pos(self.time)

            if drone["state"] == "RETURNING":
                self.move_drone_towards(drone, current_van_pos)
                drone["battery"] -= 1.0
                if (
                    np.linalg.norm(np.array(drone["pos"]) - np.array(current_van_pos))
                    < DRONE_SPEED
                ):
                    drone["state"] = "CHARGING"
                continue

            if drone["state"] == "CHARGING":
                drone["battery"] += 5.0
                drone["pos"] = current_van_pos
                if drone["battery"] >= BATTERY_LIFE:
                    drone["state"] = "COVERING"
                continue

            # --- ELASTIC CHAIN LOGIC ---
            if drone["state"] == "COVERING":
                curr_node = self.find_nearest_node(drone["pos"])
                neighbors = list(self.graph.neighbors(curr_node))
                neighbors.append(curr_node)

                # Magnet Calculation (Direction of Dirt)
                magnet_vector = np.array([0.0, 0.0])
                r, c = self.world_to_grid(drone["pos"][0], drone["pos"][1])
                scan_rad = int(COMM_RADIUS / self.resolution)
                r_min, r_max = max(0, r - scan_rad), min(self.rows, r + scan_rad)
                c_min, c_max = max(0, c - scan_rad), min(self.cols, c + scan_rad)
                local_window = self.heatmap[r_min:r_max, c_min:c_max]
                dirty_y, dirty_x = np.where(local_window > 0)

                if len(dirty_x) > 0:
                    center_y = np.mean(dirty_y)
                    center_x = np.mean(dirty_x)
                    vec_y = (center_y - (r - r_min)) * self.resolution
                    vec_x = (center_x - (c - c_min)) * self.resolution
                    magnet_vector = np.array([vec_x, vec_y])

                best_score = -float("inf")
                best_move = drone["pos"]

                # Shuffle neighbors to prevent directional bias in ties
                np.random.shuffle(neighbors)

                for candidate in neighbors:
                    score = 0

                    # --- 1. HARD CONSTRAINT: CONNECTIVITY ---
                    # Temporarily move node in graph
                    G_global.nodes[drone["id"]]["pos"] = candidate

                    # Re-evaluate edges for this candidate
                    edges_to_add = []

                    # Check Van
                    if (
                        np.linalg.norm(np.array(candidate) - np.array(current_van_pos))
                        <= COMM_RADIUS
                    ):
                        edges_to_add.append((drone["id"], "van"))

                    # Check Peers
                    for other in self.drones:
                        if other["id"] == drone["id"]:
                            continue
                        if (
                            np.linalg.norm(np.array(candidate) - np.array(other["pos"]))
                            <= COMM_RADIUS
                        ):
                            edges_to_add.append((drone["id"], other["id"]))

                    # Update Graph
                    old_edges = list(G_global.edges(drone["id"]))
                    G_global.remove_edges_from(old_edges)
                    G_global.add_edges_from(edges_to_add)

                    # THE GATEKEEPER
                    if not nx.has_path(G_global, drone["id"], "van"):
                        # Reset and SKIP immediately. No amount of dirt saves this.
                        G_global.remove_edges_from(edges_to_add)
                        G_global.add_edges_from(old_edges)
                        G_global.nodes[drone["id"]]["pos"] = drone["pos"]
                        continue

                        # Restore Graph for next calc (we only needed the boolean check)
                    G_global.remove_edges_from(edges_to_add)
                    G_global.add_edges_from(old_edges)
                    G_global.nodes[drone["id"]]["pos"] = drone["pos"]

                    # --- 2. THE SPRING (Spacing) ---
                    # Check distance to the things we are connected to
                    min_dist_to_peer = float("inf")

                    # Check vs Van
                    d_van = np.linalg.norm(
                        np.array(candidate) - np.array(current_van_pos)
                    )

                    # Repulsion Zone (0 - 80m): "Get away from me"
                    # Since COMM_RADIUS is 200m, we force them to use at least 40% of it.
                    if d_van < (COMM_RADIUS * 0.4):
                        score -= (COMM_RADIUS * 0.4 - d_van) * 5.0

                    # Peer Logic
                    for other in self.drones:
                        if other["id"] == drone["id"]:
                            continue
                        d = np.linalg.norm(np.array(candidate) - np.array(other["pos"]))
                        min_dist_to_peer = min(min_dist_to_peer, d)

                        # Strong Repulsion from Peers
                        if d < (COMM_RADIUS * 0.4):  # e.g., < 80m
                            score -= (COMM_RADIUS * 0.4 - d) * 10.0  # Push hard!

                    # --- 3. THE REWARD (Dirt) ---
                    # Immediate Dirt
                    r_c, c_c = self.world_to_grid(candidate[0], candidate[1])
                    b_rad = int(BROADCAST_RADIUS / self.resolution)
                    rmin, rmax = max(0, r_c - b_rad), min(self.rows, r_c + b_rad)
                    cmin, cmax = max(0, c_c - b_rad), min(self.cols, c_c + b_rad)
                    local_dirt = np.nansum(self.heatmap[rmin:rmax, cmin:cmax])

                    score += local_dirt * 5.0

                    # Magnet Pull (Long Range)
                    if np.linalg.norm(magnet_vector) > 0:
                        move_vec = np.array(candidate) - np.array(drone["pos"])
                        if np.linalg.norm(move_vec) > 0:
                            # Dot product to align movement with dirt mass
                            alignment = np.dot(move_vec, magnet_vector)
                            score += alignment * 0.1

                    # --- 4. EXPANSION BONUS ---
                    # If we are connected, we prefer being FAR from the van (stretching the net)
                    # This prevents them from curling back towards the start
                    score += d_van * 0.5

                    if score > best_score:
                        best_score = score
                        best_move = candidate

                # Execute Best Move
                if best_score > -99999:
                    drone["pos"] = best_move
                    self.clean_heatmap(drone["pos"])
                    drone["battery"] -= 1.0
                    # Update global graph position for next drone in loop
                    G_global.nodes[drone["id"]]["pos"] = best_move
                else:
                    # If all moves are illegal (rare), stay put
                    drone["battery"] -= 1.0

    # --- HELPERS ---
    def world_to_grid(self, x, y):
        c = int((x - self.bounds[0]) / self.resolution)
        r = int((y - self.bounds[1]) / self.resolution)
        return r, c

    def find_nearest_node(self, pos):
        # Euclidean distance to find closest mesh node
        # (For optimization: use scipy.spatial.KDTree)
        return min(
            self.graph.nodes, key=lambda n: (n[0] - pos[0]) ** 2 + (n[1] - pos[1]) ** 2
        )

    def move_drone_towards(self, drone, target):
        vec = np.array(target) - np.array(drone["pos"])
        dist = np.linalg.norm(vec)
        if dist <= DRONE_SPEED:
            drone["pos"] = target
        else:
            drone["pos"] = tuple(np.array(drone["pos"]) + (vec / dist) * DRONE_SPEED)

    def clean_heatmap(self, pos):
        # Uses BROADCAST_RADIUS
        r, c = self.world_to_grid(pos[0], pos[1])
        rad_cells = int(BROADCAST_RADIUS / self.resolution)
        r_min, r_max = max(0, r - rad_cells), min(self.rows, r + rad_cells)
        c_min, c_max = max(0, c - rad_cells), min(self.cols, c + rad_cells)

        # Apply mask
        window = self.heatmap[r_min:r_max, c_min:c_max]
        mask = self.street_mask[r_min:r_max, c_min:c_max]

        # Set to 0 only if it's a street
        np.place(window, mask, 0.0)
