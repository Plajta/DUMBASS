"""Fetch building footprints from OpenStreetMap Overpass API."""

import functools
import requests
import geopandas as gpd
from shapely.geometry import shape, Polygon
from shapely.ops import unary_union

OVERPASS_URL = "https://overpass-api.de/api/interpreter"
TIMEOUT = 60
SAFETY_BUFFER = 3.0  # meters – matches DPP/mesh.py


@functools.lru_cache(maxsize=32)
def fetch_buildings(south: float, west: float, north: float, east: float) -> tuple:
    """Fetch building footprints for a bounding box (WGS84 lat/lon).

    Args:
        south, west, north, east: Bounding box in WGS84 degrees.

    Returns:
        Tuple of Shapely polygons in EPSG:3857 (meters), buffered by SAFETY_BUFFER.
        Returns an empty tuple if the API fails or no buildings are found.
    """
    query = f"""
    [out:json][timeout:{TIMEOUT}];
    (
      way["building"]({south},{west},{north},{east});
      relation["building"]({south},{west},{north},{east});
    );
    out body;
    >;
    out skel qt;
    """

    try:
        resp = requests.post(OVERPASS_URL, data={"data": query}, timeout=TIMEOUT)
        resp.raise_for_status()
    except requests.RequestException as e:
        print(f"[buildings] Overpass request failed: {e}")
        return ()

    data = resp.json()
    elements = data.get("elements", [])

    if not elements:
        return ()

    # Collect node coordinates
    nodes = {}
    for el in elements:
        if el["type"] == "node":
            nodes[el["id"]] = (el["lon"], el["lat"])

    # Build polygons from ways
    polygons = []
    for el in elements:
        if el["type"] == "way" and "nodes" in el:
            coords = []
            for nid in el["nodes"]:
                if nid in nodes:
                    coords.append(nodes[nid])
            if len(coords) >= 4:  # Minimum for a closed polygon
                try:
                    poly = Polygon(coords)
                    if poly.is_valid and not poly.is_empty:
                        polygons.append(poly)
                except Exception:
                    continue

    if not polygons:
        return ()

    # Project to EPSG:3857 (meters) and buffer
    gdf = gpd.GeoDataFrame(geometry=polygons, crs="EPSG:4326")
    gdf = gdf.to_crs(epsg=3857)
    buffered = tuple(gdf.geometry.buffer(SAFETY_BUFFER).tolist())

    return buffered
