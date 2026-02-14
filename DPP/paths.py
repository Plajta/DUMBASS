import numpy as np
from shapely.geometry import LineString
from sklearn.cluster import KMeans
import networkx as nx


# CONFIGURATION
DRONE_SPEED = 5.0  # m/s
SIGNAL_RADIUS = 50.0  # meters (coverage radius)
BATTERY_LIFE = 600.0  # seconds (10 minutes)
N_DRONES = 10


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

        # Convert grid indices to world coordinates
        dirty_coords = [self.grid_to_world(r, c) for r, c in dirty_indices]

        # 3. ASSIGN TARGETS
        # If we have lots of points, we cluster them to find "Hotspots"
        # We ask for N clusters, where N is number of active drones
        active_drones = [d for d in self.drones if d["state"] == "COVERING"]

        targets = []
        if len(active_drones) > 0 and len(dirty_coords) >= len(active_drones):
            kmeans = KMeans(n_clusters=len(active_drones), n_init=10)
            kmeans.fit(dirty_coords)
            targets = kmeans.cluster_centers_
        elif len(dirty_coords) > 0:
            # Fallback if few points
            targets = [dirty_coords[0]] * len(active_drones)

        # 4. COMMAND EACH DRONE
        for i, drone in enumerate(self.drones):
            # --- LOGIC: BATTERY SAFETY CHECK ---
            # Calculate distance to Van
            dist_to_van = np.linalg.norm(
                np.array(drone["pos"]) - np.array(current_van_pos)
            )
            time_to_return = dist_to_van / DRONE_SPEED
            safety_margin = 30.0  # seconds

            if drone["battery"] < (time_to_return + safety_margin):
                drone["state"] = "RETURNING"

            # --- LOGIC: STATE MACHINE ---

            if drone["state"] == "RETURNING":
                # Fly towards Van
                # Simple vector math for direction
                vec = np.array(current_van_pos) - np.array(drone["pos"])
                norm = np.linalg.norm(vec)
                if norm < DRONE_SPEED:
                    drone["pos"] = current_van_pos  # Landed
                    drone["state"] = "CHARGING"
                else:
                    step = (vec / norm) * DRONE_SPEED
                    drone["pos"] = tuple(np.array(drone["pos"]) + step)

            elif drone["state"] == "CHARGING":
                drone["battery"] += 10  # Fast charge simulation
                drone["pos"] = current_van_pos  # Stuck to van
                if drone["battery"] >= BATTERY_LIFE:
                    drone["state"] = "COVERING"  # Relaunch!

            elif drone["state"] == "COVERING":
                # Fly towards assigned Target (Centroid of dirty area)
                if i < len(targets):
                    target = targets[i]

                    # Navigate using the Mesh (A* Pathfinding)
                    # Find nearest node in graph to drone and to target
                    start_node = min(
                        self.graph.nodes,
                        key=lambda n: (n[0] - drone["pos"][0]) ** 2
                        + (n[1] - drone["pos"][1]) ** 2,
                    )
                    end_node = min(
                        self.graph.nodes,
                        key=lambda n: (n[0] - target[0]) ** 2 + (n[1] - target[1]) ** 2,
                    )

                    try:
                        # Get next step in path
                        path = nx.shortest_path(
                            self.graph, start_node, end_node, weight="weight"
                        )
                        # We only move one step (or as far as speed allows)
                        if len(path) > 1:
                            # Simplified: Teleport to next node if close, or interpolate
                            # Ideally, you move along the edges.
                            next_pos = path[1]  # Step 1
                            drone["pos"] = next_pos
                    except nx.NetworkXNoPath:
                        pass  # Stuck? Stay put.

                # UPDATE COVERAGE (Burn the heatmap)
                # Find grid cells within SIGNAL_RADIUS of drone
                # (In reality, use your Raycast Visibility Polygon here!)
                # Here we use a simple distance check for speed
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
