import sys
import json
import cv2
import numpy as np
import os
import re
import math

_SAFE_SEGMENT = re.compile(r"^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$")
_SAFE_PNG = re.compile(r"^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}\.(png|tif|tiff)$", re.IGNORECASE)


def _safe_join(base_dir, *segments):
    """Join + realpath containment. Raises ValueError on traversal."""
    base_real = os.path.realpath(base_dir)
    path = os.path.realpath(os.path.join(base_real, *segments))
    if path != base_real and not path.startswith(base_real + os.sep):
        raise ValueError(f"path escapes base dir: {segments!r}")
    return path


def extract_polygon():
    input_data = sys.stdin.read()
    if not input_data:
        return

    try:
        results = json.loads(input_data)
    except Exception as e:
        print(json.dumps({"error": f"invalid JSON: {e}"}))
        return

    if not isinstance(results, list):
        print(json.dumps({"error": "expected a JSON list"}))
        return
    if len(results) > 512:
        print(json.dumps({"error": "too many results (max 512)"}))
        return

    data_dir = os.getenv("DATA_DIR", "./data")
    base_dir = os.path.join(data_dir, "eurosat", "web")

    for res in results:
        if not isinstance(res, dict):
            continue
        cat = res.get('category', '')
        fname = res.get('filename', '')
        try:
            lat = float(res.get('lat', 0.0))
            lon = float(res.get('lon', 0.0))
        except (TypeError, ValueError):
            lat, lon = 0.0, 0.0
        if not (isinstance(cat, str) and _SAFE_SEGMENT.match(cat)):
            res['targetPolygon'] = []
            res['polygonError'] = 'invalid category'
            continue
        if not (isinstance(fname, str) and _SAFE_PNG.match(fname)):
            res['targetPolygon'] = []
            res['polygonError'] = 'invalid filename'
            continue
        if not (math.isfinite(lat) and math.isfinite(lon)
                and -90.0 <= lat <= 90.0 and -180.0 <= lon <= 180.0):
            res['targetPolygon'] = []
            res['polygonError'] = 'invalid lat/lon'
            continue

        cos_lat = max(math.cos(math.radians(lat)), 1e-4)

        try:
            path = _safe_join(base_dir, cat, fname)
        except ValueError:
            res['targetPolygon'] = []
            res['polygonError'] = 'path traversal blocked'
            continue
        polygon = []
        if os.path.exists(path):
            img = cv2.imread(path, cv2.IMREAD_GRAYSCALE)
            if img is not None:
                # Apply Gaussian Blur to reduce noise
                blurred = cv2.GaussianBlur(img, (5, 5), 0)
                # Apply Canny Edge Detection
                edges = cv2.Canny(blurred, 50, 150)
                # Dilate to connect edges
                kernel = np.ones((3,3), np.uint8)
                dilated = cv2.dilate(edges, kernel, iterations=1)

                # Find contours
                contours, _ = cv2.findContours(dilated, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
                if contours:
                    # Get largest contour
                    largest = max(contours, key=cv2.contourArea)

                    # Simplify contour slightly
                    epsilon = 0.005 * cv2.arcLength(largest, True)
                    approx = cv2.approxPolyDP(largest, epsilon, True)

                    # Minimum of 3 points required for a polygon
                    if len(approx) >= 3:
                        deg_per_px_lat = 0.00009
                        deg_per_px_lon = 0.00009 / cos_lat
                        for pt in approx:
                            x, y = int(pt[0][0]), int(pt[0][1])
                            # EuroSAT images are 64x64. 10m per pixel.
                            # center is (32, 32).
                            # 10m is roughly 0.00009 degrees latitude; longitude scales by 1 / cos(lat).
                            point_lat = max(-90.0, min(90.0, lat + (32 - y) * deg_per_px_lat))
                            point_lon = lon + (x - 32) * deg_per_px_lon
                            polygon.append([float(point_lat), float(point_lon)])

        # If no polygon found, image missing, or contour too small, just make a basic targeting bracket box
        if not polygon:
            d_lat = 0.002
            d_lon = d_lat / cos_lat
            north = min(90.0, lat + d_lat)
            south = max(-90.0, lat - d_lat)
            polygon = [
                [north, lon - d_lon],
                [north, lon + d_lon],
                [south, lon + d_lon],
                [south, lon - d_lon]
            ]

        res['targetPolygon'] = polygon

    print(json.dumps(results))

if __name__ == '__main__':
    extract_polygon()
