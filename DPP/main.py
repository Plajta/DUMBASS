import geopandas as gpd
import numpy as np
from matplotlib import pyplot as plt
from matplotlib.animation import FuncAnimation
from shapely.geometry import box
from matplotlib.collections import LineCollection
from mesh import generate_mesh_meters, get_buildings
from batch import DUMBASS_Simulation_Batch
from export import export_drone_paths_to_geojson

PATH_GJ = "../data/WGS_budova.geojson"
REL_RATE = 5


if __name__ == "__main__":
    # Define your User Area (in Meters directly or projected)
    # (Assuming you want a 500x500m box around the first building for testing)
    user_area_latlon = box(minx=13.38, miny=49.745, maxx=13.4, maxy=49.755)
    user_area_gdf = gpd.GeoSeries([user_area_latlon], crs=4326).to_crs(epsg=3857)
    user_area = user_area_gdf.iloc[0]

    obstacles = get_buildings(PATH_GJ)

    nav_mesh = generate_mesh_meters(user_area, obstacles, False)
    print(nav_mesh)

    # 1. Define a fake Van Path (e.g., straight line through the city)
    min_x, min_y, max_x, max_y = user_area.bounds
    van_path_coords = [(1490139, 6402700), (1490450, 6403500)]

    # Setup
    # 1. Setup
    sim = DUMBASS_Simulation_Batch(nav_mesh, user_area.bounds, van_path_coords)

    # 2. Run for 5 minutes (300 seconds)
    # This usually takes < 5 seconds to compute on a modern laptop
    simulation_data = sim.run_batch(steps=100)
    export_drone_paths_to_geojson(simulation_data)

    # Check results
    print(f"Generated {len(simulation_data)} frames of data.")

    # --- CONFIGURATION CHECK ---
    # Ensure these match your simulation settings
    PLAYBACK_SPEED = 50  # ms per frame
    COMM_RADIUS_VIS = 200.0  # Re-define to be safe

    # Setup Figure
    fig, ax = plt.subplots(figsize=(10, 10))
    minx, miny, maxx, maxy = user_area.bounds

    # 1. Background (Static)
    # Darker gray for contrast
    gpd.GeoSeries(obstacles).plot(ax=ax, color="#333", alpha=0.6)
    bx, by = user_area.exterior.xy
    ax.plot(bx, by, "b--", lw=1, alpha=0.5)

    # 2. Dynamic Actors
    # Heatmap
    display_map = np.zeros_like(simulation_data[0]["heatmap"])
    heatmap_img = ax.imshow(
        display_map,
        extent=[minx, maxx, miny, maxy],
        origin="lower",
        cmap="Reds",
        alpha=0.8,
        vmin=0,
        vmax=1,
        zorder=1,  # Bottom layer
    )

    # Objects
    # Note the high Z-orders to keep them on top
    conn_lines = LineCollection(
        [], colors="cyan", lw=2.0, alpha=0.9, zorder=15
    )  # Thick bright lines
    ax.add_collection(conn_lines)

    (van_dot,) = ax.plot(
        [], [], "s", color="dodgerblue", ms=10, markeredgecolor="white", zorder=20
    )
    drone_scatter = ax.scatter([], [], s=80, marker="D", edgecolors="white", zorder=21)

    time_text = ax.text(
        0.02,
        0.98,
        "",
        transform=ax.transAxes,
        color="white",
        fontsize=12,
        fontweight="bold",
        va="top",
        zorder=30,
    )
    ax.set_xlim(minx, maxx)
    ax.set_ylim(miny, maxy)

    # Helper to sanitize data for Matplotlib
    def to_point(pos):
        return (float(pos[0]), float(pos[1]))

    def update_playback(frame_idx):
        # GET DATA
        snapshot = simulation_data[frame_idx]

        # 1. Van
        vx, vy = snapshot["van_pos"]
        van_dot.set_data([vx], [vy])

        # 2. Drones
        drones = snapshot["drones"]
        # Extract positions as a clean Numpy array for Scatter
        d_pos = np.array([d["pos"] for d in drones])
        drone_scatter.set_offsets(d_pos)

        # Colors
        colors = [
            "lime"
            if d["state"] == "COVERING"
            else "orange"
            if d["state"] == "RETURNING"
            else "red"
            for d in drones
        ]
        drone_scatter.set_facecolors(colors)

        # 3. Heatmap
        # Re-apply mask to frame
        current_map = snapshot["heatmap"].copy()
        current_map[~sim.street_mask] = np.nan
        heatmap_img.set_data(current_map)

        # 4. Connectivity Lines (The Fix)
        segments = []
        van_p = np.array([vx, vy])

        # We use explicit loops and conversions to ensure the list format is:
        # [ [(x1,y1), (x2,y2)], [(x3,y3), (x4,y4)] ]

        # Drone <-> Van
        for d in drones:
            p_arr = np.array(d["pos"])
            if np.linalg.norm(p_arr - van_p) <= COMM_RADIUS_VIS:
                segments.append([to_point(d["pos"]), to_point((vx, vy))])

        # Drone <-> Drone
        for i in range(len(drones)):
            for j in range(i + 1, len(drones)):
                p1 = np.array(drones[i]["pos"])
                p2 = np.array(drones[j]["pos"])
                if np.linalg.norm(p1 - p2) <= COMM_RADIUS_VIS:
                    segments.append([to_point(p1), to_point(p2)])

        # Update the collection
        conn_lines.set_segments(segments)

        # Text
        time_text.set_text(
            f"PLAYBACK: {snapshot['time']}s | Connections: {len(segments)}"
        )
        return van_dot, drone_scatter, heatmap_img, conn_lines, time_text

    print(f"Rendering {len(simulation_data)} frames...")
    anim = FuncAnimation(
        fig,
        update_playback,
        frames=len(simulation_data),
        interval=PLAYBACK_SPEED,
        blit=False,
    )
    plt.show()
    anim.save("../out/drones.gif", "imagemagick", 2)
