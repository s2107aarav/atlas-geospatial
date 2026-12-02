import re
import json
import urllib.request
import urllib.parse
import os
import platform
import threading
import torch
from transformers import AutoTokenizer, AutoModel

PRITHVI_SPECTRAL_CHANNELS = (
    "B02 (Blue), B03 (Green), B04 (Red), B8A (Narrow NIR), B11 (SWIR1), B12 (SWIR2)"
)


def detect_torch_device() -> str:
    """Detect the active PyTorch compute device at runtime."""
    try:
        if torch.cuda.is_available():
            return "cuda"
    except Exception:
        pass
    try:
        mps = getattr(torch.backends, "mps", None)
        if mps is not None and mps.is_available():
            return "mps"
    except Exception:
        pass
    return "cpu"


def detect_hardware_device() -> str:
    """Return a human-readable description of the active runtime compute device."""
    try:
        if torch.cuda.is_available():
            try:
                name = torch.cuda.get_device_name(0)
                return f"CUDA GPU ({name})"
            except Exception:
                return "CUDA GPU"
    except Exception:
        pass
    try:
        mps = getattr(torch.backends, "mps", None)
        if mps is not None and mps.is_available():
            return "Apple Silicon MPS (Metal Performance Shaders)"
    except Exception:
        pass
    return f"CPU ({platform.machine() or 'unknown'})"

# Canonical EuroSAT Land Cover Classes with rich physical semantic anchors
EUROSAT_ANCHORS = {
    "River": "rivers, waterways, streams, canals, flowing water, oxbow bends, drainage channels, riparian corridors",
    "SeaLake": "lakes, seas, oceans, reservoirs, deep water bodies, coastal lagoons, ponds, open surface water",
    "Forest": "dense forests, woodland canopies, timberlands, jungles, pine trees, conifer stands, deciduous woods, tree cover",
    "Highway": "highways, roads, motorways, autobahns, freeways, asphalt corridors, traffic infrastructure, transport lanes",
    "Industrial": "industrial complexes, factories, refineries, manufacturing plants, warehouses, power stations, depots, industrial zones",
    "Residential": "residential areas, cities, towns, urban housing blocks, apartment buildings, suburbs, metropolitan developments",
    "AnnualCrop": "annual agricultural crop fields, farmlands, cultivated harvest rows, wheat, corn, grain fields, tillage",
    "Pasture": "pastures, grasslands, open green meadows, grazing lands, plains, turf, rural savannah",
    "HerbaceousVegetation": "herbaceous vegetation, shrublands, natural bush, heathlands, wild scrub, chaparral, brushland",
    "PermanentCrop": "permanent crops, vineyards, fruit orchards, olive groves, perennial plantations, agroforestry"
}

# Semantic Intent Anchors
INTENT_ANCHORS = {
    "SYSTEM_TELEMETRY": "system diagnostic, foundation model status, hardware specs, GPU MPS health, parameter count, database vector index status, broker queue telemetry",
    "SPECTRAL_EXPLAIN": "spectral physics, band wavelengths, NDVI formula, NDWI calculation, reflectance spectrum, chlorophyll absorption, infrared channels, red edge cliff, false color",
    "ORBITAL_SEARCH": "search, scan, locate, find geospatial satellite imagery, detect terrain, retrieve Sentinel-2 multispectral tiles, map land cover targets"
}

SEARCH_MODE_ANCHORS = {
    "HYBRID": "hybrid multi-modal search combining neural visual embeddings and physical spectral indices",
    "PRITHVI_ONLY": "neural visual semantic embedding search using IBM NASA Prithvi 100M foundation model only",
    "SPECTRAL_ONLY": "physical spectral reflectance and band ratio search using NDVI and NDWI indices only"
}

class GeoNLPNeuralAgent:
    # Pinned by default; override only via env for tested upgrades.
    DEFAULT_REVISION = os.getenv('NLP_MODEL_REVISION', '1110a243fdf4706b3f48f1d95db1a4f5529b4d41')

    def __init__(self, model_id=None, device=None):
        model_id = model_id or os.getenv('NLP_MODEL_ID', 'sentence-transformers/all-MiniLM-L6-v2')
        local_only = os.getenv('NLP_MODEL_LOCAL_ONLY', 'true').lower() in ('1', 'true', 'yes')
        allow_remote = os.getenv('NLP_ALLOW_REMOTE', 'false').lower() in ('1', 'true', 'yes')
        self.device = device or os.getenv('NLP_DEVICE') or detect_torch_device()
        print(f"[GeoNLPNeuralAgent] Initializing on device: {self.device}", flush=True)

        load_kwargs = {"revision": self.DEFAULT_REVISION, "trust_remote_code": False}
        try:
            self.tokenizer = AutoTokenizer.from_pretrained(model_id, local_files_only=local_only, **load_kwargs)
            self.model = AutoModel.from_pretrained(model_id, local_files_only=local_only, **load_kwargs).to(self.device)
        except Exception as first_err:
            # Online fallback is opt-in only: arbitrary model code is RCE.
            if not allow_remote:
                raise RuntimeError(
                    f"NLP model '{model_id}' not in local cache and NLP_ALLOW_REMOTE != true; "
                    "refusing remote model fetch (supply-chain).") from first_err
            self.tokenizer = AutoTokenizer.from_pretrained(model_id, local_files_only=False, **load_kwargs)
            self.model = AutoModel.from_pretrained(model_id, local_files_only=False, **load_kwargs).to(self.device)
        self.model.eval()

        from collections import OrderedDict
        self._model_lock = threading.Lock()
        self._geocode_lock = threading.Lock()
        self.geocode_cache = OrderedDict()
        self.geocode_cache_max = int(os.getenv('GEOCODE_CACHE_MAX', '1000'))
        self._precompute_anchors()
        print(f"[GeoNLPNeuralAgent] Precomputed embeddings for {len(self.class_embeddings)} classes and {len(self.intent_embeddings)} intents.", flush=True)

    def _encode(self, texts):
        if isinstance(texts, str):
            texts = [texts]
        with self._model_lock, torch.no_grad():
            inputs = self.tokenizer(texts, padding=True, truncation=True, return_tensors='pt').to(self.device)
            out = self.model(**inputs)
            # Mean pooling
            attention_mask = inputs['attention_mask'].unsqueeze(-1)
            embeddings = (out.last_hidden_state * attention_mask).sum(dim=1) / attention_mask.sum(dim=1).clamp(min=1e-9)
            return embeddings / embeddings.norm(dim=-1, keepdim=True)

    def _precompute_anchors(self):
        # Class embeddings
        self.class_names = list(EUROSAT_ANCHORS.keys())
        class_texts = [f"{cls}: {desc}" for cls, desc in EUROSAT_ANCHORS.items()]
        self.class_embeddings = self._encode(class_texts)

        # Intent embeddings
        self.intent_names = list(INTENT_ANCHORS.keys())
        intent_texts = list(INTENT_ANCHORS.values())
        self.intent_embeddings = self._encode(intent_texts)

        # Search mode embeddings
        self.mode_names = list(SEARCH_MODE_ANCHORS.keys())
        mode_texts = list(SEARCH_MODE_ANCHORS.values())
        self.mode_embeddings = self._encode(mode_texts)

    def _cache_geocode(self, key, value):
        with self._geocode_lock:
            self.geocode_cache[key] = value
            self.geocode_cache.move_to_end(key)
            while len(self.geocode_cache) > self.geocode_cache_max:
                self.geocode_cache.popitem(last=False)

    def geocode(self, place_name: str):
        """Live geocoding against OpenStreetMap Nominatim with bounded LRU cache."""
        clean_name = place_name.strip()
        if not clean_name or len(clean_name) > 200:
            return None
        cache_key = clean_name.lower()
        with self._geocode_lock:
            cached = self.geocode_cache.get(cache_key)
            if cached is not None:
                self.geocode_cache.move_to_end(cache_key)
                return cached

        try:
            encoded = urllib.parse.quote(clean_name)
            url = f"https://nominatim.openstreetmap.org/search?q={encoded}&format=json&limit=1"
            req = urllib.request.Request(url, headers={'User-Agent': 'OSINT-Research-Tool/1.0 (lawful public-source geocoding)'})
            with urllib.request.urlopen(req, timeout=4) as resp:
                data = json.loads(resp.read().decode('utf-8'))
                if data:
                    item = data[0]
                    raw_box = item.get('boundingbox', [])
                    if len(raw_box) == 4:
                        # Nominatim returns [min_lat, max_lat, min_lon, max_lon] as strings
                        min_lat = float(raw_box[0])
                        max_lat = float(raw_box[1])
                        min_lon = float(raw_box[2])
                        max_lon = float(raw_box[3])

                        display_name = item.get('display_name', clean_name)

                        # Check European Sentinel-2 baseline coverage [35°-70°N, -12° to 35°E]
                        is_covered = (35.0 <= max_lat and min_lat <= 70.0 and -12.0 <= max_lon and min_lon <= 35.0)

                        res = {
                            "locationName": clean_name.title(),
                            "displayName": display_name,
                            "minLat": min_lat,
                            "maxLat": max_lat,
                            "minLon": min_lon,
                            "maxLon": max_lon,
                            "bounds": [min_lat, max_lat, min_lon, max_lon],
                            "isCoveredByDataset": is_covered,
                            "coverageNotice": None if is_covered else f"Geographic Target ({clean_name.title()}: {min_lat:.1f}°-{max_lat:.1f}°N, {min_lon:.1f}°-{max_lon:.1f}°E) is outside the European Sentinel-2 baseline coverage. Executing global multi-spectral spectral matching across active catalog."
                        }
                        self._cache_geocode(cache_key, res)
                        return res
        except Exception as e:
            print(f"[GeoNLPNeuralAgent] Nominatim lookup error for '{clean_name}': {e}")

        return None

    def _query_indexed_vector_count(self):
        """Query live PostgreSQL when a DSN or libpq connection environment is configured."""
        db_url = os.getenv("DATABASE_URL", "").strip()
        if not db_url and not os.getenv("PGHOST"):
            return None
        conn = None
        cur = None
        try:
            import psycopg2
            conn = psycopg2.connect(db_url, connect_timeout=2)
            cur = conn.cursor()
            cur.execute("SELECT COUNT(*) FROM tactical_terrain")
            row = cur.fetchone()
            return int(row[0]) if row and row[0] is not None else None
        except Exception as e:
            print(f"[GeoNLPNeuralAgent] Live DB vector count unavailable: {e}", flush=True)
            return None
        finally:
            if cur is not None:
                try:
                    cur.close()
                except Exception:
                    pass
            if conn is not None:
                try:
                    conn.close()
                except Exception:
                    pass

    def extract_location_candidate(self, text: str):
        """Extract place names using preposition context and capitalized token sequences"""
        # 1. Look for prepositions: in, near, around, across, over, at, of
        prep_match = re.search(r'\b(?:in|near|around|across|over|at|along|of)\s+([A-Z][a-zA-Z\s]{2,25}|[a-zA-Z\s]{3,20})\b', text, re.IGNORECASE)
        if prep_match:
            candidate = prep_match.group(1).strip()
            # filter out non-locations like 'germany with high ndvi'
            candidate = re.split(r'\b(?:with|having|using|and|for|mode|top|limit)\b', candidate, flags=re.IGNORECASE)[0].strip()
            if candidate and len(candidate) >= 3:
                return candidate

        # 2. Look for capitalized nouns
        cap_matches = re.findall(r'\b([A-Z][a-z]+(?:\s+[A-Z][a-z]+)*)\b', text)
        for c in cap_matches:
            if c.lower() not in ['find', 'scan', 'locate', 'show', 'search', 'overview', 'explain', 'system', 'prithvi', 'sentinel']:
                return c

        return None

    def parse_directive(
        self,
        query: str,
        previous_class=None,
        previous_location=None,
        previous_mode=None,
        indexed_vectors_count=None,
    ):
        raw_query = query.strip()
        q_emb = self._encode(raw_query)

        vector_count = (
            int(indexed_vectors_count)
            if indexed_vectors_count is not None
            else self._query_indexed_vector_count()
        )
        hardware_device = detect_hardware_device()
        vector_count_label = (
            f"{vector_count:,}" if vector_count is not None else "unknown (live DB not connected)"
        )

        # 1. Intent Detection via Semantic Cosine Similarity
        intent_sims = (q_emb @ self.intent_embeddings.T).squeeze(0)
        top_intent_idx = intent_sims.argmax().item()
        top_intent = self.intent_names[top_intent_idx]
        intent_score = intent_sims[top_intent_idx].item()

        # Handle Intent: SYSTEM_TELEMETRY
        explicit_system_telemetry = re.match(
            r"^(?:(?:show|check|display)\s+)?(?:the\s+)?(?:system|hardware|model)\b.*\b(?:telemetry|diagnostics?|health|status)\b",
            raw_query, re.IGNORECASE,
        )
        if explicit_system_telemetry or (top_intent == "SYSTEM_TELEMETRY" and intent_score > 0.35):
            return {
                "query": raw_query,
                "intent": "SYSTEM_TELEMETRY",
                "title": "ATLAS INFRASTRUCTURE & FOUNDATION MODEL DIAGNOSTIC",
                "modelId": "ibm-nasa-geospatial/Prithvi-EO-1.0-100M",
                "modelClass": "Temporal Vision Transformer MAE (12 Transformer Blocks, 12 Heads)",
                "parameterCount": "112,639,488 parameters (112.6M)",
                "embeddingDimension": 768,
                "hardwareDevice": hardware_device,
                "databaseIndexedVectors": vector_count,
                "indexType": "Configured PostgreSQL pgvector HNSW index (vector_cosine_ops)",
                "messageBus": "Configured RabbitMQ task transport",
                "stateStore": "Configured Redis task state store",
                "spectralChannels": PRITHVI_SPECTRAL_CHANNELS,
                "executionPlan": [
                    f"Verify NASA-IBM Prithvi 100M neural backbone on {hardware_device}",
                    "Inspect AMQP message broker queue latency and consumer health",
                    "Probe Redis cluster task state synchronization",
                    f"Confirm pgvector HNSW cosine similarity index integrity across {vector_count_label} embeddings"
                ],
                "suggestions": [
                    "Scan for river networks in Germany",
                    "Explain Sentinel-2 spectral indices",
                    "Locate industrial complexes near France"
                ]
            }

        # Handle Intent: SPECTRAL_EXPLAIN
        if top_intent == "SPECTRAL_EXPLAIN" and intent_score > 0.35:
            return {
                "query": raw_query,
                "intent": "SPECTRAL_EXPLAIN",
                "title": "MULTISPECTRAL REFLECTANCE & INDEX PHYSICS",
                "spectralInsight": "Sentinel-2 Multi-Spectral Reflectance Characteristics:\n"
                    + "• B02 (490nm, Blue) & B03 (560nm, Green): Rayleigh scattering sensitive; high water penetration.\n"
                    + "• B04 (665nm, Red): Chlorophyll-a absorption minimum in photosynthesizing vegetation.\n"
                    + "• B8A (865nm, Narrow NIR), B11 (1610nm, SWIR1) & B12 (2190nm, SWIR2): Prithvi-EO-1.0 HLS canopy moisture, mineral, and near-infrared reflectance channels.\n"
                    + "• Normalized Difference Vegetation Index (NDVI): (B8A - B04) / (B8A + B04) -> Dense canopies yield > 0.6.\n"
                    + "• Normalized Difference Water Index (NDWI): (B03 - B8A) / (B03 + B8A) -> Hydrological bodies yield > 0.2.\n"
                    + "• Spectral Angle Mapper (SAM): Computes n-dimensional radian angle between reference vector and observed spectral curve.",
                "executionPlan": [
                    "Acquire calibrated Level-2A surface reflectance spectrum",
                    "Compute vegetation (NDVI) and moisture (NDWI) ratio indices",
                    "Describe the band inputs needed for a false-color composite",
                    "Calculate Spectral Angle Mapper (SAM) when two measured signatures are available"
                ],
                "suggestions": [
                    "Find forests in Germany with NDVI > 0.5",
                    "Scan for rivers in France",
                    "System diagnostic check"
                ]
            }

        # 2. Terrain Class Matching via Semantic Cosine Similarity
        class_sims = (q_emb @ self.class_embeddings.T).squeeze(0)
        top_class_idx = class_sims.argmax().item()
        matched_class = self.class_names[top_class_idx]
        class_confidence = class_sims[top_class_idx].item()

        # Preserve deterministic handling for unambiguous dataset vocabulary.
        # Embedding similarity is useful for paraphrases, but it can give a
        # low score to an exact query such as "locate rivers near Rhine".
        explicit_terms = {
            "River": ("river", "rivers", "stream", "streams", "waterway", "waterways", "canal", "canals"),
            "SeaLake": ("lake", "lakes", "sea", "seas", "ocean", "oceans", "reservoir", "reservoirs"),
            "Forest": ("forest", "forests", "woodland", "woodlands", "jungle", "canopy"),
            "Highway": ("highway", "highways", "road", "roads", "motorway", "autobahn", "freeway"),
            "Industrial": ("industrial", "factory", "factories", "refinery", "manufacturing", "warehouse"),
            "Residential": ("residential", "urban", "housing", "suburb", "suburbs", "building", "buildings"),
            "AnnualCrop": ("crop", "crops", "farmland", "farmlands", "agriculture", "field", "fields"),
            "Pasture": ("pasture", "pastures", "grassland", "grasslands", "meadow", "meadows", "grazing"),
            "HerbaceousVegetation": ("herbaceous", "shrub", "shrubs", "heath", "brush"),
            "PermanentCrop": ("orchard", "orchards", "vineyard", "vineyards", "plantation", "plantations"),
        }
        explicit_class = next(
            (terrain for terrain, terms in explicit_terms.items()
             if any(re.search(rf"\b{re.escape(term)}\b", raw_query, re.IGNORECASE) for term in terms)),
            None,
        )
        if explicit_class:
            matched_class = explicit_class
            class_confidence = max(class_confidence, 0.85)

        # Inherit previous class if user is doing a refinement query (e.g. "now only above 90%")
        if class_confidence < 0.25 and previous_class:
            matched_class = previous_class
            class_confidence = 0.85

        # 3. Dynamic Geocoding via Nominatim
        loc_candidate = self.extract_location_candidate(raw_query)
        geo_info = None
        if loc_candidate:
            geo_info = self.geocode(loc_candidate)
        elif previous_location:
            geo_info = self.geocode(previous_location)

        # 4. Search Mode Matching via Semantic Cosine Similarity
        mode_sims = (q_emb @ self.mode_embeddings.T).squeeze(0)
        top_mode_idx = mode_sims.argmax().item()
        search_mode = self.mode_names[top_mode_idx]
        if mode_sims[top_mode_idx].item() < 0.30:
            search_mode = previous_mode or "HYBRID"

        # 5. Extract Numeric Parameters (Top-K & Threshold)
        top_k = 5
        topk_match = re.search(r'\b(?:top|best|return|show|limit|count)\s*-?\s*(\d{1,2})\b', raw_query, re.IGNORECASE)
        if topk_match:
            top_k = max(1, min(20, int(topk_match.group(1))))
        elif re.search(r'\b(?:single|one|best)\b', raw_query, re.IGNORECASE):
            top_k = 1

        threshold = 0.0
        thresh_match = re.search(r'\b(?:threshold|confidence|similarity|cutoff)\s*(?:of|at|=)?\s*(0?\.\d+|1(?:\.0+)?|\d{1,3})%?\b', raw_query, re.IGNORECASE)
        if thresh_match:
            val = float(thresh_match.group(1))
            threshold = val / 100.0 if val > 1.0 else val
            threshold = max(0.0, min(1.0, threshold))

        # A zero-shot argmax always returns a class, even for unrelated text.
        # Require a search intent and a meaningful class score before launching.
        class_scores = torch.sort(class_sims, descending=True).values
        class_margin = (class_scores[0] - class_scores[1]).item() if class_scores.numel() > 1 else 1.0
        is_clarification = (
            (top_intent != "ORBITAL_SEARCH" and not explicit_class)
            or (intent_score < 0.30 and not explicit_class)
            or class_confidence < 0.22
            or (class_margin < 0.015 and not previous_class and not explicit_class)
        )
        intent = "CLARIFICATION_REQUIRED" if is_clarification else "ORBITAL_SEARCH"

        result = {
            "query": raw_query,
            "intent": intent,
            "terrainClass": None if is_clarification else matched_class,
            "confidence": round(class_confidence, 2),
            "searchMode": search_mode,
            "topK": top_k,
            "threshold": threshold,
            "locationName": geo_info["locationName"] if geo_info else (loc_candidate.title() if loc_candidate else None),
            "isCoveredByDataset": geo_info["isCoveredByDataset"] if geo_info else True,
            "coverageNotice": geo_info["coverageNotice"] if geo_info else None,
            "bounds": geo_info["bounds"] if (geo_info and geo_info["isCoveredByDataset"]) else None,
            "minLat": geo_info["minLat"] if (geo_info and geo_info["isCoveredByDataset"]) else None,
            "maxLat": geo_info["maxLat"] if (geo_info and geo_info["isCoveredByDataset"]) else None,
            "minLon": geo_info["minLon"] if (geo_info and geo_info["isCoveredByDataset"]) else None,
            "maxLon": geo_info["maxLon"] if (geo_info and geo_info["isCoveredByDataset"]) else None,
            "entities": {
                "terrain": None if is_clarification else matched_class,
                "location": geo_info["locationName"] if geo_info else loc_candidate,
                "mode": search_mode,
                "topK": top_k,
                "threshold": threshold
            },
            "executionPlan": [
                f"Neural Zero-Shot Entity Resolution: Terrain={matched_class if not is_clarification else 'Unresolved'} (confidence: {int(class_confidence*100)}%), Region={geo_info['locationName'] if geo_info else 'Global Index'}",
                "Acquire Sentinel-2 multispectral reference frame (B02, B03, B04, B8A, B11, B12)",
                "Run 12-layer Vision Transformer forward pass for 768-D Prithvi embedding",
                f"Traverse pgvector HNSW index across {vector_count_label} vectors with spatial/spectral constraints",
                "Synthesize multi-modal rankings and stream telemetry to MapLibre GIS HUD"
            ],
            "suggestions": [
                "Find river networks in Bavaria",
                "Scan for industrial complexes near Paris",
                "Explain Sentinel-2 spectral indices",
                "Foundation model telemetry check"
            ]
        }

        return result
