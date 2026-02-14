import geopandas as gpd
from shapely.geometry import Point, Polygon, box
from shapely.strtree import STRtree
import networkx as nx
import numpy as np
import matplotlib.pyplot as plt


def get_buildings(path):
    # 1. LOAD & PROJECT (Ensure this happens fresh)
    # Load your file again to be safe
    gdf = gpd.read_file(path)

    # Force projection to Meters (EPSG:3857)
    if gdf.crs.to_epsg() != 3857:
        print(f"Reprojecting from {gdf.crs.to_epsg()} to 3857...")
        gdf = gdf.to_crs(epsg=3857)

    # 2. PREPARE OBSTACLES
    SAFETY_BUFFER = 3.0
    # Create the buffered geometries
    buffered_geoms = gdf.geometry.buffer(SAFETY_BUFFER).tolist()

    return buffered_geoms


def generate_mesh_meters(user_area:Polygon, obstacles:list, debug=False) -> nx.Graph:

    buffered_geoms = obstacles

    if debug:
        # 3. DEBUG: SANITY CHECK COORDINATES
        # We check the bounds of the first building vs the bounds of the user area
        b_bounds = buffered_geoms[0].bounds
        u_bounds = user_area.bounds
        print("\n--- DEBUG INFO ---")
        print(f"Building Coord Sample: {b_bounds}")
        print(f"User Area Coord Sample: {u_bounds}")
        # If one looks like (40.7, -74) and the other (4500000, -8000000), that was the bug.
        print("------------------\n")

    # 4. BUILD TREE & GRID
    tree = STRtree(buffered_geoms)
    GRID_SIZE = 5.0
    min_x, min_y, max_x, max_y = user_area.bounds
    x_coords = np.arange(min_x, max_x, GRID_SIZE)
    y_coords = np.arange(min_y, max_y, GRID_SIZE)
    candidate_points = [Point(x, y) for x in x_coords for y in y_coords]

    # 5. QUERY THE TREE
    # In Shapely 2.0, this returns a (2, N) array
    # Row 0: Index of Building, Row 1: Index of Point
    if debug:
        print(f"Checking {len(candidate_points)} points...")
    indices = tree.query(candidate_points, predicate="intersects")

    # Collect indices of points that hit buildings
    bad_point_indices = set(indices[0]) if len(indices) > 0 else set()

    if debug:
        print(f"Found {len(bad_point_indices)} bad points (collisions).")

    # 6. BUILD GRAPH
    nav_mesh = nx.Graph()
    valid_nodes = []

    for i, p in enumerate(candidate_points):
        if i not in bad_point_indices:
            # Double check it is inside user box (handles irregular shapes)
            if user_area.contains(p):
                nav_mesh.add_node((p.x, p.y), pos=(p.x, p.y))
                valid_nodes.append((p.x, p.y))

    for x, y in valid_nodes:
        # Check 4 neighbors (Up, Down, Left, Right)
        # You can add diagonals here too for smoother movement
        neighbors = [
            (x + GRID_SIZE, y),
            (x - GRID_SIZE, y),
            (x, y + GRID_SIZE),
            (x, y - GRID_SIZE),
            (x + GRID_SIZE, y + GRID_SIZE),
            (x + GRID_SIZE, y - GRID_SIZE),
            (x - GRID_SIZE, y + GRID_SIZE),
            (x - GRID_SIZE, y - GRID_SIZE),
        ]

        for n in neighbors:
            if nav_mesh.has_node(n):
                nav_mesh.add_edge((x, y), n, weight=GRID_SIZE)

    if debug:
        print(f"Navigation Mesh created with {nav_mesh.number_of_nodes()} clean nodes.")
        visualize(nav_mesh, user_area, buffered_geoms)

    return nav_mesh

def visualize(nav_mesh, user_area, obstacles):
    # 7. VISUALIZE IMMEDIATELY
    # Plotting using the EXACT same lists we just used
    fig, ax = plt.subplots(figsize=(10, 10))
    # Plot the Buffered Buildings (Red)
    gpd.GeoSeries(obstacles).plot(ax=ax, color="red", alpha=0.5)
    # Plot the Valid Points (Green)
    pos = nx.get_node_attributes(nav_mesh, "pos")
    # Draw Edges (Green lines - where drones can fly)
    nx.draw_networkx_edges(nav_mesh, pos, ax=ax, edge_color="green", alpha=0.3, width=1)
    # Plot the User Area (Blue)
    x, y = user_area.exterior.xy
    ax.plot(x, y, c="blue", linestyle="--")
    plt.show()
