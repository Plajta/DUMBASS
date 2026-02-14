from pathlib import Path
import json

import folium
from folium.plugins import Draw
import streamlit as st
from streamlit_folium import st_folium

from api import send_geojson
from geocoder import search_location
from simulation import run_simulation

st.set_page_config(layout="wide", initial_sidebar_state="collapsed")


if "map_lat" not in st.session_state:
    st.session_state.map_lat = 20.0
if "map_lon" not in st.session_state:
    st.session_state.map_lon = 0.0
if "map_zoom" not in st.session_state:
    st.session_state.map_zoom = 3
if "drone_data" not in st.session_state:
    st.session_state.drone_data = None
if "sim_request" not in st.session_state:
    st.session_state.sim_request = None
if "sim_status" not in st.session_state:
    st.session_state.sim_status = None

# ── Run pending simulation BEFORE rendering the map ──
# This way drone_data is populated before the map draws, no st.rerun() needed.
if st.session_state.sim_request is not None:
    req = st.session_state.sim_request
    st.session_state.sim_request = None  # consume the request
    # Save the intended view so it overrides search after the search logic runs
    if "view" in req:
        st.session_state.sim_view = req["view"]
    with st.spinner("Running DPP simulation…"):
        result = run_simulation(req["geojson"], num_drones=req["num_drones"], steps=req["steps"])
    drone_count = len(result.get("drones", []))
    if drone_count > 0:
        st.session_state.drone_data = result
        st.session_state.sim_status = ("success", f"Simulated {drone_count} drone traces")
    else:
        st.session_state.sim_status = ("warning", "No navigable area found — try a larger rectangle or a different location.")

styles_dir = Path(__file__).parent / "styles"
global_css = (styles_dir / "global.css").read_text()
header_css = (styles_dir / "header.css").read_text()
panel_css = (styles_dir / "panel.css").read_text()
st.markdown(f"<style>{global_css}\n{header_css}\n{panel_css}</style>", unsafe_allow_html=True)

search_col, title_col = st.columns([4, 1])
with search_col:
    query = st.text_input(
        "search",
        placeholder="Search location…",
        label_visibility="collapsed",
        key="search_input",
    )
with title_col:
    st.markdown(
        '<p class="header-title" style="text-align:right;margin:0;padding:0.35rem 0;">GeoDrone</p>',
        unsafe_allow_html=True,
    )

if query:
    results = search_location(query, limit=5)
    if results:
        options = {r["name"]: r for r in results}
        selected = st.selectbox(
            "Results",
            options=list(options.keys()),
            label_visibility="collapsed",
            key="search_results",
        )
        if selected:
            loc = options[selected]
            st.session_state.map_lat = loc["lat"]
            st.session_state.map_lon = loc["lon"]
            bbox = loc["bbox"]  # [south, north, west, east]
            lat_span = abs(bbox[1] - bbox[0])
            if lat_span < 0.005:
                st.session_state.map_zoom = 17
            elif lat_span < 0.02:
                st.session_state.map_zoom = 16
            elif lat_span < 0.05:
                st.session_state.map_zoom = 15
            elif lat_span < 0.15:
                st.session_state.map_zoom = 13
            elif lat_span < 0.5:
                st.session_state.map_zoom = 12
            elif lat_span < 2:
                st.session_state.map_zoom = 10
            elif lat_span < 5:
                st.session_state.map_zoom = 7
            else:
                st.session_state.map_zoom = 4
    else:
        st.markdown(
            '<p style="color:#555;font-size:0.8rem;margin:0;">No results found.</p>',
            unsafe_allow_html=True,
        )

# Apply simulation view AFTER search (so it takes priority over search zoom)
if "sim_view" in st.session_state and st.session_state.sim_view is not None:
    sv = st.session_state.sim_view
    st.session_state.map_lat = sv["lat"]
    st.session_state.map_lon = sv["lon"]
    st.session_state.map_zoom = sv["zoom"]
    st.session_state.sim_view = None

# ── Two-column layout: map (left) + panel (right) ──
map_col, panel_col = st.columns([4, 1])

m = folium.Map(
    location=[st.session_state.map_lat, st.session_state.map_lon],
    zoom_start=st.session_state.map_zoom,
    min_zoom=3,
    max_bounds=True,
    min_lat=-85,
    max_lat=85,
    min_lon=-180,
    max_lon=180,
)

Draw(
    export=False,
    draw_options={
        "polyline": False,
        "polygon": False,
        "circle": False,
        "marker": False,
        "circlemarker": False,
        "rectangle": {
            "shapeOptions": {
                "color": "#9c5656",
                "weight": 2,
                "fillOpacity": 0.1,
            }
        },
    },
    edit_options={"edit": True, "remove": True},
).add_to(m)

# Draw drone traces if we have data
if st.session_state.drone_data:
    for drone in st.session_state.drone_data.get("drones", []):
        color = drone["color"]
        trace = drone["trace"]
        name = drone["name"]

        # Draw the path line
        path_coords = [[p["lat"], p["lon"]] for p in trace]
        folium.PolyLine(
            path_coords,
            color=color,
            weight=2,
            opacity=0.6,
            dash_array="6",
        ).add_to(m)

        # Draw each point
        for j, point in enumerate(trace):
            is_last = j == len(trace) - 1
            folium.CircleMarker(
                location=[point["lat"], point["lon"]],
                radius=4 if is_last else 2,
                color=color,
                fill=True,
                fill_color=color,
                fill_opacity=1.0 if is_last else 0.6,
                tooltip=f"{name} • {point['timestamp']}" if is_last else None,
                popup=f"<b>{name}</b><br>{point['lat']}, {point['lon']}<br>{point['timestamp']}" if is_last else None,
            ).add_to(m)

with map_col:
    output = st_folium(m, use_container_width=True, height=870, returned_objects=["all_drawings"])

with panel_col:
    st.markdown('<p class="panel-heading">Area Selection</p>', unsafe_allow_html=True)
    st.markdown(
        '<p class="panel-hint">Draw a rectangle on the map to select the area, configure the simulation, and run it.</p>',
        unsafe_allow_html=True,
    )

    # Show simulation status message (persists until next run)
    if st.session_state.sim_status:
        level, msg = st.session_state.sim_status
        st.session_state.sim_status = None
        if level == "success":
            st.success(msg)
        else:
            st.warning(msg)

    drawings = output.get("all_drawings") if output else None

    if drawings:
        features = []
        for drawing in drawings:
            if drawing and drawing.get("geometry"):
                features.append({
                    "type": "Feature",
                    "geometry": drawing["geometry"],
                    "properties": drawing.get("properties", {}),
                })

        if features:
            geojson = {"type": "FeatureCollection", "features": features}
            st.markdown(
                f'<p class="panel-label">{len(features)} area{"s" if len(features) > 1 else ""} selected</p>',
                unsafe_allow_html=True,
            )

            geojson_str = json.dumps(geojson, indent=2)
            st.code(geojson_str, language="json")

            # Simulation parameters
            st.markdown('<p class="panel-label">Simulation Settings</p>', unsafe_allow_html=True)
            num_drones = st.slider("Drones", min_value=1, max_value=10, value=5, key="num_drones")
            sim_steps = st.slider("Time Steps", min_value=50, max_value=300, value=150, step=10, key="sim_steps")

            col1, col2 = st.columns(2)
            with col1:
                st.download_button(
                    label="⬇ Download",
                    data=geojson_str,
                    file_name="selection.geojson",
                    mime="application/geo+json",
                    use_container_width=True,
                )
            with col2:
                run_clicked = st.button("▶ Run Simulation", use_container_width=True)

            if run_clicked:
                # Compute the center of the drawn area to preserve map view
                all_lats = []
                all_lons = []
                for f in features:
                    for ring in f["geometry"].get("coordinates", []):
                        for pt in ring:
                            all_lons.append(pt[0])
                            all_lats.append(pt[1])

                # Calculate zoom from rectangle size
                sim_view = {}
                if all_lats:
                    sim_view["lat"] = (min(all_lats) + max(all_lats)) / 2
                    sim_view["lon"] = (min(all_lons) + max(all_lons)) / 2
                    span = max(max(all_lats) - min(all_lats), max(all_lons) - min(all_lons))
                    if span < 0.002:
                        sim_view["zoom"] = 18
                    elif span < 0.005:
                        sim_view["zoom"] = 17
                    elif span < 0.01:
                        sim_view["zoom"] = 16
                    elif span < 0.03:
                        sim_view["zoom"] = 15
                    elif span < 0.06:
                        sim_view["zoom"] = 14
                    elif span < 0.15:
                        sim_view["zoom"] = 13
                    else:
                        sim_view["zoom"] = 12

                # Queue the simulation — it will run at the top of the NEXT rerun,
                # BEFORE the map renders, so traces appear without a jarring refresh.
                st.session_state.sim_request = {
                    "geojson": geojson,
                    "num_drones": num_drones,
                    "steps": sim_steps,
                    "view": sim_view,
                }
                st.rerun()
        else:
            st.markdown(
                '<p class="panel-empty">No rectangles drawn yet.</p>',
                unsafe_allow_html=True,
            )
    else:
        st.markdown(
            '<p class="panel-empty">No rectangles drawn yet.</p>',
            unsafe_allow_html=True,
        )

