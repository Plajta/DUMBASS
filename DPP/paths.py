import numpy as np
from shapely.geometry import LineString
from sklearn.cluster import MiniBatchKMeans
from scipy.spatial import KDTree
import networkx as nx


# CONFIGURATION
DRONE_SPEED = 5.0  # m/s
SIGNAL_RADIUS = 50.0  # meters (coverage radius)
BATTERY_LIFE = 600.0  # seconds (10 minutes)
N_DRONES = 10

# How often to re-run clustering (every N simulation steps)
CLUSTER_INTERVAL = 10


class DUMBASS_Simulation:
    def __init__(self, nav_graph, user_area_bounds, van_path_coords):
        self.graph = nav_graph
        self.bounds = user_area_bounds  # (minx, miny, maxx, maxy)

        # 1. THE HEATMAP (Ground Truth)
        # We discretize the ground into 5m pixels
        # 1.0 = Needs Signal, 0.0 = Has Signal
        self.resolution = 5.0
        self.cols = int((self.bounds[2] - self.bounds[0]) / self.resolution)
        self.rows = int((self.bounds[3] - self.bounds[1]) / self.resolution)
        self.heatmap = np.zeros((self.rows, self.cols))

        for node in self.graph.nodes:
            r, c = self.world_to_grid(node[0], node[1])
            if 0 <= r < self.rows and 0 <= c < self.cols:
                self.heatmap[r, c] = 1.0

        # 2. THE VAN (The Moving Base)
        # van_path_coords is a list of (x, y) tuples
        self.van_path = LineString(van_path_coords)
        self.van_speed = 3.0  # m/s
        self.time = 0

        # 3. THE DRONES
        self.drones = []
        for i in range(N_DRONES):
            self.drones.append(
                {
                    "id": i,
                    "pos": van_path_coords[0],  # Start at van start
                    "battery": BATTERY_LIFE,
                    "state": "IDLE",  # IDLE, COVERING, RETURNING, CHARGING
                    "path": [],  # Queue of nodes to fly to
                    "_cached_path": [],  # Cached A* path for reuse
                    "_cached_target": None,  # Target the cached path was computed for
                }
            )

        # 4. SPATIAL INDEX for fast nearest-node lookups (KDTree)
        self._node_list = list(self.graph.nodes)
        if self._node_list:
            self._node_coords = np.array(self._node_list)
            self._kdtree = KDTree(self._node_coords)
        else:
            self._node_coords = np.empty((0, 2))
            self._kdtree = None

        # 5. CACHED CLUSTERING state
        self._cached_targets = []
        self._last_cluster_step = -CLUSTER_INTERVAL  # Force first run

    def _nearest_node(self, x, y):
        """Find the nearest graph node to (x, y) using KDTree — O(log n)."""
        if self._kdtree is None:
            return None
        _, idx = self._kdtree.query([x, y])
        return self._node_list[idx]

    def get_van_pos(self, t):
        # Interpolate van position along the line based on speed * time
        distance = self.van_speed * t
        if distance > self.van_path.length:
            return self.van_path.coords[-1]  # Stopped at end

        # Shapely interpolate
        p = self.van_path.interpolate(distance)
        return (p.x, p.y)

    def grid_to_world(self, r, c):
        x = self.bounds[0] + c * self.resolution
        y = self.bounds[1] + r * self.resolution
        return x, y

    def world_to_grid(self, x, y):
        c = int((x - self.bounds[0]) / self.resolution)
        r = int((y - self.bounds[1]) / self.resolution)
        return r, c

    def plan_drone_moves(self):
        # 1. GET VAN POSITION (Current and Predicted Future)
        current_van_pos = self.get_van_pos(self.time)

        # 2. FIND "DIRTY" SPOTS (Where coverage is needed)
        # Get indices where heatmap == 1.0
        dirty_indices = np.argwhere(self.heatmap > 0.5)

        if len(dirty_indices) == 0:
            return  # Mission Complete!

        # 3. ASSIGN TARGETS (only re-cluster every CLUSTER_INTERVAL steps)
        active_drones = [d for d in self.drones if d["state"] == "COVERING"]
        need_recluster = (self.time - self._last_cluster_step) >= CLUSTER_INTERVAL

        if need_recluster and len(active_drones) > 0:
            # Convert grid indices to world coordinates
            dirty_coords = np.column_stack([
                self.bounds[0] + dirty_indices[:, 1] * self.resolution,
                self.bounds[1] + dirty_indices[:, 0] * self.resolution,
            ])

            if len(dirty_coords) >= len(active_drones):
                kmeans = MiniBatchKMeans(
                    n_clusters=len(active_drones),
                    n_init=1,
                    max_iter=10,
                    batch_size=min(1000, len(dirty_coords)),
                )
                kmeans.fit(dirty_coords)
                self._cached_targets = kmeans.cluster_centers_
            elif len(dirty_coords) > 0:
                self._cached_targets = [dirty_coords[0]] * len(active_drones)

            self._last_cluster_step = self.time

        targets = self._cached_targets

        # 4. COMMAND EACH DRONE
        for i, drone in enumerate(self.drones):
            # --- LOGIC: BATTERY SAFETY CHECK ---
            # Calculate distance to Van
            dx = drone["pos"][0] - current_van_pos[0]
            dy = drone["pos"][1] - current_van_pos[1]
            dist_to_van = (dx * dx + dy * dy) ** 0.5
            time_to_return = dist_to_van / DRONE_SPEED
            safety_margin = 30.0  # seconds

            if drone["battery"] < (time_to_return + safety_margin):
                drone["state"] = "RETURNING"
                drone["_cached_path"] = []  # Invalidate cached path

            # --- LOGIC: STATE MACHINE ---

            if drone["state"] == "RETURNING":
                # Fly towards Van
                # Simple vector math for direction
                vec_x = current_van_pos[0] - drone["pos"][0]
                vec_y = current_van_pos[1] - drone["pos"][1]
                norm = (vec_x * vec_x + vec_y * vec_y) ** 0.5
                if norm < DRONE_SPEED:
                    drone["pos"] = current_van_pos  # Landed
                    drone["state"] = "CHARGING"
                else:
                    scale = DRONE_SPEED / norm
                    drone["pos"] = (
                        drone["pos"][0] + vec_x * scale,
                        drone["pos"][1] + vec_y * scale,
                    )

            elif drone["state"] == "CHARGING":
                drone["battery"] += 10  # Fast charge simulation
                drone["pos"] = current_van_pos  # Stuck to van
                if drone["battery"] >= BATTERY_LIFE:
                    drone["state"] = "COVERING"  # Relaunch!
                    drone["_cached_path"] = []

            elif drone["state"] == "COVERING":
                # Fly towards assigned Target (Centroid of dirty area)
                if i < len(targets):
                    target = targets[i]

                    # Check if we need to recompute the path
                    # (new target or cached path exhausted)
                    target_key = (round(target[0], 1), round(target[1], 1))
                    if (not drone["_cached_path"]
                            or drone["_cached_target"] != target_key):
                        # Navigate using the Mesh (A* Pathfinding)
                        start_node = self._nearest_node(*drone["pos"])
                        end_node = self._nearest_node(target[0], target[1])

                        if start_node and end_node:
                            try:
                                path = nx.shortest_path(
                                    self.graph, start_node, end_node, weight="weight"
                                )
                                drone["_cached_path"] = path[1:]  # Skip current node
                                drone["_cached_target"] = target_key
                            except nx.NetworkXNoPath:
                                drone["_cached_path"] = []

                    # Follow the cached path
                    if drone["_cached_path"]:
                        drone["pos"] = drone["_cached_path"].pop(0)

                # UPDATE COVERAGE (Burn the heatmap)
                r, c = self.world_to_grid(drone["pos"][0], drone["pos"][1])
                rad_cells = int(SIGNAL_RADIUS / self.resolution)

                # Simple square burn around drone (faster than circle)
                r_min = max(0, r - rad_cells)
                r_max = min(self.rows, r + rad_cells)
                c_min = max(0, c - rad_cells)
                c_max = min(self.cols, c + rad_cells)

                # Mark as covered (0.0)
                self.heatmap[r_min:r_max, c_min:c_max] = 0.0

            # Decrease Battery
            drone["battery"] -= 1.0  # 1 second passed