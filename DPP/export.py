import json
from pyproj import Transformer
from shapely.geometry import mapping, LineString


def export_drone_paths_to_geojson(history_data, output_filename="../out/drone_missions.json"):
    """
    Converts simulation history into a GeoJSON FeatureCollection.
    Projects coordinates back to Lat/Lon (WGS84).
    """

    # 1. Setup Transformer (Meters -> Lat/Lon)
    # Ensure source matches your data (3857 is standard Web Mercator)
    to_wgs84 = Transformer.from_crs("EPSG:3857", "EPSG:4326", always_xy=True)

    # 2. Organize data by Drone ID
    # paths = { 0: [(x,y), (x,y)...], 1: [...] }
    drone_paths = {}

    # Extract coordinates
    for frame in history_data:
        for d in frame["drones"]:
            d_id = d["id"]
            if d_id not in drone_paths:
                drone_paths[d_id] = []

            # Project (x, y) meters -> (lon, lat) degrees
            x, y = d["pos"]
            lon, lat = to_wgs84.transform(x, y)

            drone_paths[d_id].append((lon, lat))

    # 3. Build GeoJSON Features
    features = []

    for d_id, coords in drone_paths.items():
        # Create a LineString (Path)
        # Simplify: If points are too close, you might want to filter them to save file size
        line = LineString(coords)

        feature = {
            "type": "Feature",
            "properties": {
                "drone_id": d_id,
                "mission_type": "coverage",
                "point_count": len(coords),
            },
            "geometry": mapping(line),  # Shapely converts to GeoJSON geometry
        }
        features.append(feature)

    geojson_obj = {"type": "FeatureCollection", "features": features}

    # 4. Save to file
    with open(output_filename, "w") as f:
        json.dump(geojson_obj, f)

    print(f"Successfully exported {len(features)} drone paths to {output_filename}")
    return geojson_obj

