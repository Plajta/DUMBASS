import requests

API_BASE_URL = "https://your-api.example.com"  # TODO: replace with real endpoint
API_TIMEOUT = 30


def send_geojson(geojson: dict, endpoint: str = "/areas") -> dict:
    """Send a GeoJSON FeatureCollection to the API.

    Args:
        geojson: A GeoJSON FeatureCollection dict.
        endpoint: API endpoint path (appended to API_BASE_URL).

    Returns:
        dict with "success" (bool), "status_code" (int | None),
        and "data" or "error" (str).
    """
    url = f"{API_BASE_URL}{endpoint}"

    try:
        resp = requests.post(
            url,
            json=geojson,
            headers={"Content-Type": "application/json"},
            timeout=API_TIMEOUT,
        )
        resp.raise_for_status()
        return {
            "success": True,
            "status_code": resp.status_code,
            "data": resp.json() if resp.text else {},
        }
    except requests.exceptions.ConnectionError:
        return {"success": False, "status_code": None, "error": "Connection failed — is the API running?"}
    except requests.exceptions.Timeout:
        return {"success": False, "status_code": None, "error": f"Request timed out after {API_TIMEOUT}s."}
    except requests.exceptions.HTTPError as e:
        return {"success": False, "status_code": e.response.status_code, "error": e.response.text}
    except Exception as e:
        return {"success": False, "status_code": None, "error": str(e)}
