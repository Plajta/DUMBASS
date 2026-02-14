"""Bridge between the web app and the DPP drone simulation engine."""

import sys
import os
from datetime import datetime, timedelta

import numpy as np
import geopandas as gpd
from pyproj import Transformer
from shapely.geometry import box

# Add DPP to the import path
_dpp_dir = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "DPP")
sys.path.insert(0, _dpp_dir)

from mesh import generate_mesh_meters  # noqa: E402
from paths import DUMBASS_Simulation   # noqa: E402

from buildings import fetch_buildings  # noqa: E402

# Coordinate transformers (WGS84 ↔ Web Mercator)
_to_3857 = Transformer.from_crs("EPSG:4326", "EPSG:3857", always_xy=True)
_to_4326 = Transformer.from_crs("EPSG:3857", "EPSG:4326", always_xy=True)

DRONE_COLORS = ["#e74c3c", "#3498db", "#2ecc71", "#f39c12", "#9b59b6",
                "#1abc9c", "#e67e22", "#8e44ad", "#2c3e50", "#d35400"]
DRONE_NAMES = ["Alpha", "Bravo", "Charlie", "Delta", "Echo",
               "Foxtrot", "Golf", "Hotel", "India", "Juliet"]


def run_simulation(geojson: dict, num_drones: int = 5, steps: int = 150) -> dict:
    """Run the DPP drone simulation for a user-drawn GeoJSON rectangle.

    Args:
        geojson: GeoJSON FeatureCollection with at least one Polygon feature.
        num_drones: Number of drones (1–10).
        steps: Number of simulation time-steps to run.

    Returns:
        dict matching the drone trace format used by app.py:
        {
            "drones": [
                {
                    "id": "drone-1",
                    "name": "Alpha",
                    "color": "#e74c3c",
                    "trace": [{"lat": ..., "lon": ..., "timestamp": ...}, ...]
                }, ...
            ]
        }
    """
    # 1. Extract bounding box from the GeoJSON features
    all_coords = []
    for feature in geojson.get("features", []):
        geom = feature.get("geometry", {})
        if geom.get("type") == "Polygon":
            for ring in geom.get("coordinates", []):
                for point in ring:
                    all_coords.append(point)  # [lon, lat]

    if not all_coords:
        return {"drones": []}

    lons = [c[0] for c in all_coords]
    lats = [c[1] for c in all_coords]
    south, north = min(lats), max(lats)
    west, east = min(lons), max(lons)

    # 2. Fetch buildings from OSM Overpass (already in EPSG:3857, buffered)
    obstacles = fetch_buildings(south, west, north, east)

    # 3. Build the user area polygon in EPSG:3857
    min_x, min_y = _to_3857.transform(west, south)
    max_x, max_y = _to_3857.transform(east, north)
    user_area = box(min_x, min_y, max_x, max_y)

    # 4. Generate navigation mesh
    nav_mesh = generate_mesh_meters(user_area, obstacles, debug=False)

    if nav_mesh.number_of_nodes() == 0:
        # No navigable space (area is entirely buildings)
        return {"drones": []}

    # 5. Define a van path (diagonal across the area for better spread)
    van_path_coords = [(min_x, min_y), (max_x, max_y)]

    # 6. Create and configure the simulation
    # Temporarily override drone count
    import paths as paths_mod
    original_n = paths_mod.N_DRONES
    paths_mod.N_DRONES = num_drones

    sim = DUMBASS_Simulation(nav_mesh, user_area.bounds, van_path_coords)

    # Restore
    paths_mod.N_DRONES = original_n

    # Drones start as IDLE — we launch them one by one from the van
    # so they start at different positions and spread out naturally.
    launch_interval = max(1, steps // (num_drones + 1))

    # 7. Run the simulation and collect traces
    traces = {i: [] for i in range(len(sim.drones))}
    t0 = datetime(2026, 2, 14, 10, 0, 0)

    for step in range(steps):
        sim.time = step

        # Stagger launches: activate one drone every launch_interval steps
        drone_idx = step // launch_interval
        if drone_idx < len(sim.drones):
            d = sim.drones[drone_idx]
            if d["state"] == "IDLE":
                d["state"] = "COVERING"
                d["pos"] = sim.get_van_pos(step)  # Launch from current van position

        sim.plan_drone_moves()

        for i, d in enumerate(sim.drones):
            if d["state"] == "IDLE":
                continue  # Not launched yet, skip
            x, y = d["pos"]
            lon, lat = _to_4326.transform(x, y)
            timestamp = (t0 + timedelta(seconds=step)).isoformat()
            traces[i].append({
                "lat": round(lat, 6),
                "lon": round(lon, 6),
                "timestamp": timestamp,
            })

    # 8. Package into the expected output format
    drones_out = []
    for i in range(len(sim.drones)):
        drones_out.append({
            "id": f"drone-{i + 1}",
            "name": DRONE_NAMES[i % len(DRONE_NAMES)],
            "color": DRONE_COLORS[i % len(DRONE_COLORS)],
            "trace": traces[i],
        })

    return {"drones": drones_out}
