"""Phase 3: weight-free temporal utilities for Prithvi-EO-2.0 (stdlib+numpy only).

No torch import here — fast unit tests. The torch adapter
(prithvi_v2_adapter.py) imports these helpers.
"""
import datetime as _dt

# Pinned 2.0-TL family. Default: 100M-TL (fits single-GPU/CPU boxes).
V2_100M_TL_MODEL_ID = "ibm-nasa-geospatial/Prithvi-EO-2.0-100M-TL"
V2_100M_TL_REVISION = "2c84e383194986040f883cc43d7869002c425e1b"
V2_100M_TL_CHECKPOINT = "Prithvi_EO_V2_100M_TL.pt"
V2_300M_TL_MODEL_ID = "ibm-nasa-geospatial/Prithvi-EO-2.0-300M-TL"
V2_300M_TL_REVISION = "63adbd39c271da4c42f447e69b1a7c91a338cdc9"
V2_PREPROCESSING_VERSION = "2.0.0-hls-6band-tl"

# HLS v2.0 channel order (NOT Sentinel-2 B05-B07 RedEdge): Blue, Green, Red,
# Narrow NIR, SWIR1, SWIR2. Named by S2 equivalent to avoid confusion with
# the 1.0 EuroSAT B05/B06/B07 RedEdge channels.
V2_BAND_NAMES = ["B02", "B03", "B04", "B8A", "B11", "B12"]
V2_NUM_CHANNELS = 6
V2_IMG_SIZE = 224
V2_NUM_FRAMES = 3  # operational T (TerraTorch backbone_num_frames / n_timesteps)
V2_EMBED_DIM = 768

# HLS reflectance normalization (config.json pretrained_cfg).
V2_CHANNEL_MEANS = (1087.0, 1342.0, 1433.0, 2734.0, 1958.0, 1363.0)
V2_CHANNEL_STDS = (2248.0, 2179.0, 2178.0, 1850.0, 1242.0, 1049.0)


class TemporalWindowError(ValueError):
    """Raised when dates cannot form an honest temporal window (never padded silently)."""


def parse_date(raw):
    """Strict YYYYMMDD (series layout) or ISO date/datetime. Returns date."""
    if raw is None:
        raise TemporalWindowError("missing date")
    if isinstance(raw, _dt.datetime):
        return raw.date()
    if isinstance(raw, _dt.date):
        return raw
    s = str(raw).strip()
    if not s:
        raise TemporalWindowError("missing date")
    for fmt in ("%Y%m%d", "%Y-%m-%d", "%Y-%m-%dT%H:%M:%S", "%Y-%m-%dT%H:%M:%SZ"):
        try:
            return _dt.datetime.strptime(s, fmt).date()
        except Exception:
            continue
    raise TemporalWindowError("unparseable date: %r" % (raw,))


def select_window(dated, num_frames=V2_NUM_FRAMES):
    """Pick exactly num_frames entries, chronological, evenly spaced.

    dated: iterable of (date_like, payload). Returns list of (date, payload)
    [oldest, ..., newest]. Raises TemporalWindowError on <2 distinct dates,
    duplicate dates, or undated entries. No silent padding: one date can
    never become a temporal sequence.
    """
    items = [(parse_date(d), p) for d, p in dated]
    if not items:
        raise TemporalWindowError("no dated frames")
    seen = set()
    for d, _ in items:
        if d in seen:
            raise TemporalWindowError("duplicate date %s" % d.isoformat())
        seen.add(d)
    if len(seen) < 2:
        raise TemporalWindowError("need >=2 distinct dates for a temporal window")
    items.sort(key=lambda t: t[0])
    if len(items) <= num_frames:
        if len(items) < num_frames:
            raise TemporalWindowError(
                "only %d distinct dates, need exactly %d (no padding)" % (len(items), num_frames))
        return items
    # Evenly spaced indices from oldest to newest, endpoints pinned.
    idx = sorted({round(i * (len(items) - 1) / (num_frames - 1)) for i in range(num_frames)})
    while len(idx) < num_frames:  # rounding collisions: fill nearest unused
        for i in range(len(items)):
            if i not in idx:
                idx.append(i)
                break
        idx = sorted(idx)
    return [items[i] for i in idx[:num_frames]]


def temporal_coords(dates):
    """(T,2) float32 rows of (year, day-of-year) for V2 TemporalEncoder.

    Returns None when any date is None (dropout-tolerant path, recorded).
    """
    import numpy as np
    if dates is None or any(d is None for d in dates):
        return None
    rows = []
    for d in dates:
        if isinstance(d, _dt.datetime):
            d = d.date()
        rows.append((float(d.year), float(d.timetuple().tm_yday)))
    return np.array(rows, dtype="float32")


def location_coords(lat, lon):
    """(2,) float32 (lat, lon) for V2 LocationEncoder. None when unknown."""
    import numpy as np
    if lat is None or lon is None:
        return None
    lat, lon = float(lat), float(lon)
    if not (-90.0 <= lat <= 90.0 and -180.0 <= lon <= 180.0):
        raise TemporalWindowError("location out of range")
    return np.array((lat, lon), dtype="float32")
