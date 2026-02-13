"""Geocoding via OpenStreetMap Nominatim (free, no API key)."""

import unicodedata
import requests

NOMINATIM_URL = "https://nominatim.openstreetmap.org/search"
USER_AGENT = "GeoDrone/1.0"
TIMEOUT = 10


def strip_diacritics(text: str) -> str:
    """Remove diacritics: č→c, ü→u, etc."""
    nfkd = unicodedata.normalize("NFKD", text)
    return "".join(c for c in nfkd if not unicodedata.combining(c))


def search_location(query: str, limit: int = 5) -> list[dict]:
    """Search for a location by name.

    Case-insensitive and diacritic-insensitive — Nominatim handles this
    natively, but we also normalize the query as a safety net.

    Returns a list of dicts with keys: name, lat, lon, bbox.
    """
    if not query or not query.strip():
        return []

    normalized = strip_diacritics(query.strip())

    try:
        resp = requests.get(
            NOMINATIM_URL,
            params={
                "q": normalized,
                "format": "jsonv2",
                "limit": limit,
                "addressdetails": 1,
            },
            headers={"User-Agent": USER_AGENT},
            timeout=TIMEOUT,
        )
        resp.raise_for_status()
    except requests.RequestException:
        return []

    results = []
    for item in resp.json():
        results.append({
            "name": item.get("display_name", ""),
            "lat": float(item["lat"]),
            "lon": float(item["lon"]),
            "bbox": [float(x) for x in item["boundingbox"]],  # [s, n, w, e]
        })

    return results
