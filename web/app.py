from pathlib import Path
import json

import folium
from folium.plugins import Draw
import streamlit as st
from streamlit_folium import st_folium

from api import send_geojson
from geocoder import search_location

st.set_page_config(layout="wide", initial_sidebar_state="collapsed")


if "map_lat" not in st.session_state:
    st.session_state.map_lat = 20.0
if "map_lon" not in st.session_state:
    st.session_state.map_lon = 0.0
if "map_zoom" not in st.session_state:
    st.session_state.map_zoom = 3

styles_dir = Path(__file__).parent / "styles"
global_css = (styles_dir / "global.css").read_text()
header_css = (styles_dir / "header.css").read_text()
sidebar_css = (styles_dir / "sidebar.css").read_text()
st.markdown(f"<style>{global_css}\n{header_css}\n{sidebar_css}</style>", unsafe_allow_html=True)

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
            if lat_span < 0.01:
                st.session_state.map_zoom = 14
            elif lat_span < 0.1:
                st.session_state.map_zoom = 11
            elif lat_span < 1:
                st.session_state.map_zoom = 8
            elif lat_span < 5:
                st.session_state.map_zoom = 6
            else:
                st.session_state.map_zoom = 4
    else:
        st.markdown(
            '<p style="color:#555;font-size:0.8rem;margin:0;">No results found.</p>',
            unsafe_allow_html=True,
        )


with st.sidebar:
    st.markdown('<p class="sidebar-heading">Area Selection</p>', unsafe_allow_html=True)
    st.markdown(
        '<p class="sidebar-hint">Draw a rectangle on the map to select an area.</p>',
        unsafe_allow_html=True,
    )

    geojson_container = st.container()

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

output = st_folium(m, use_container_width=True, height=870, returned_objects=["all_drawings"])

with geojson_container:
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
                f'<p class="sidebar-label">{len(features)} area{"s" if len(features) > 1 else ""} selected</p>',
                unsafe_allow_html=True,
            )

            geojson_str = json.dumps(geojson, indent=2)
            st.code(geojson_str, language="json")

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
                send_clicked = st.button("↗ Send to API", use_container_width=True)

            if send_clicked:
                with st.spinner("Sending..."):
                    result = send_geojson(geojson)
                if result["success"]:
                    st.success(f"Sent! (HTTP {result['status_code']})")
                else:
                    st.error(result["error"])
        else:
            st.markdown(
                '<p class="sidebar-empty">No rectangles drawn yet.</p>',
                unsafe_allow_html=True,
            )
    else:
        st.markdown(
            '<p class="sidebar-empty">No rectangles drawn yet.</p>',
            unsafe_allow_html=True,
        )

