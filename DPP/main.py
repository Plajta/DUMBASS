import geopandas as gpd
import numpy as np
from matplotlib import pyplot as plt
from matplotlib.animation import FuncAnimation
from shapely.geometry import box
from mesh import generate_mesh_meters, get_buildings
from paths import DUMBASS_Simulation

PATH_GJ = "../data/WGS_budova.geojson"


if __name__ == "__main__":
    # Define your User Area (in Meters directly or projected)
    # (Assuming you want a 500x500m box around the first building for testing)
    user_area_latlon = box(minx=13.38, miny=49.745, maxx=13.39, maxy=49.75)
    user_area_gdf = gpd.GeoSeries([user_area_latlon], crs=4326).to_crs(epsg=3857)
    user_area = user_area_gdf.iloc[0]

    obstacles = get_buildings(PATH_GJ)

    nav_mesh = generate_mesh_meters(user_area, obstacles, False)
    print(nav_mesh)

    # 1. Define a fake Van Path (e.g., straight line through the city)
    min_x, min_y, max_x, max_y = user_area.bounds
    van_path_coords = [(1490139, 6402700), (1490450, 6403500)]
    sim = DUMBASS_Simulation(nav_mesh, user_area.bounds, van_path_coords)

    # 3. Set initial state
    for d in sim.drones:
        d["state"] = "COVERING"

    # --- SETUP THE FIGURE ONCE ---
    fig, ax = plt.subplots(figsize=(10, 10))

    # 1. Draw Static Background (Buildings & Boundary) - THIS RUNS ONLY ONCE
    minx, miny, maxx, maxy = sim.bounds
    # Plot buildings
    gpd.GeoSeries(obstacles).plot(ax=ax, color="gray", alpha=0.3, edgecolor="#999")
    # Plot boundary
    bx, by = user_area.exterior.xy
    ax.plot(bx, by, color="blue", linestyle="--", linewidth=1)

    # 2. Initialize Dynamic Actors (The things that move)
    # A. The Heatmap (We create an image object)
    heatmap_img = ax.imshow(
        sim.heatmap,
        extent=[minx, maxx, miny, maxy],
        origin="lower",
        cmap="Reds",
        alpha=0.6,
        vmin=0,
        vmax=1,
        animated=True,  # Tell matplotlib this moves
    )

    # B. The Van (A blue dot)
    (van_dot,) = ax.plot(
        [], [], "bo", markersize=12, markeredgecolor="white", zorder=5, animated=True
    )

    # C. The Drones (A Scatter plot is best for changing colors individually)
    # We initialize it with empty data
    drone_scatter = ax.scatter(
        [], [], s=100, marker="^", edgecolors="black", zorder=6, animated=True
    )

    # Set titles and limits
    ax.set_xlim(minx, maxx)
    ax.set_ylim(miny, maxy)
    title_text = ax.text(
        0.02, 0.98, "", transform=ax.transAxes, va="top", fontweight="bold"
    )

    def init():
        """Initial state of the animation"""
        van_dot.set_data([], [])
        drone_scatter.set_offsets(np.empty((0, 2)))
        return van_dot, drone_scatter, heatmap_img, title_text

    # --- THE UPDATE LOOP ---
    def update(frame):
        # 1. Run the Physics/Logic Step
        sim.time = frame
        sim.plan_drone_moves()  # This calculates new positions and updates sim.heatmap

        # 2. Update Van Visuals
        vx, vy = sim.get_van_pos(frame)
        van_dot.set_data([vx], [vy])  # Must be sequences

        # 3. Update Drone Visuals
        # Collect positions and colors
        d_coords = []
        d_colors = []

        for d in sim.drones:
            d_coords.append(d["pos"])

            # Color Logic
            if d["state"] == "COVERING":
                d_colors.append("lime")
            elif d["state"] == "RETURNING":
                d_colors.append("orange")
            elif d["state"] == "CHARGING":
                d_colors.append("red")
            else:
                d_colors.append("gray")

        # Update Scatter Plot
        if len(d_coords) > 0:
            drone_scatter.set_offsets(d_coords)
            drone_scatter.set_facecolors(d_colors)

        # 4. Update Heatmap Visuals
        # We just swap the data array! Super fast.
        heatmap_img.set_data(sim.heatmap)

        # 5. Update Text
        title_text.set_text(
            f"Time: {frame}s | Battery: {int(sim.drones[0]['battery'])}s"
        )

        # Return list of artists that changed
        return van_dot, drone_scatter, heatmap_img, title_text

    anim = FuncAnimation(
        fig,
        update,
        init_func=init,
        frames=300,
        interval=500,
        blit=True,  # This turns on the optimization (don't redraw background)
    )

    # Render to HTML5 Video
    print("Rendering animation... please wait...")
    plt.show()
