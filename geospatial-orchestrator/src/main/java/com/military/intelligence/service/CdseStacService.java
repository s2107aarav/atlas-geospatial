package com.military.intelligence.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.military.intelligence.domain.StacScene;
import com.military.intelligence.service.collector.CollectorSupport;
import com.military.intelligence.service.collector.RateLimitedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * real Sentinel-2 substrate via the free CDSE STAC catalogue.
 * Fixed host only (no arbitrary fetching — SSRF impossible by construction).
 * Search is live against stac.dataspace.copernicus.eu; failures are explicit
 * (502 unavailable, 429 throttled), never silent or simulated.
 *
 * Honest limits (Phase 1): scene METADATA is real and ledgered. Band assets
 * are credentialed CDSE S3 JP2s, so no public COG exists to tile yet —
 * scenes report tileable=false with the reason. Full-product download and
 * S3-backed TiTiler arrive with CDSE S3 credentials (documented follow-up).
 */
@Service
public class CdseStacService {

    private static final Logger log = LoggerFactory.getLogger(CdseStacService.class);

    static final String DEFAULT_BASE = "https://stac.dataspace.copernicus.eu/v1";
    static final String COLLECTION = "sentinel-2-l2a";
    static final int MAX_RETRIES = 3;
    static final long MIN_INTERVAL_MS = 2000;
    static final long CACHE_TTL_MS = 600_000;
    static final int CACHE_MAX = 200;

    private final String baseUrl;
    private final HttpClient http;
    private final ObjectMapper mapper = new ObjectMapper();
    private final ConcurrentHashMap<String, CacheEntry> cache = new ConcurrentHashMap<>();
    private long lastUpstreamAt = 0;

    record CacheEntry(String body, long at) {}

    @org.springframework.beans.factory.annotation.Autowired
    public CdseStacService(@Value("${cdse.stac.base-url:https://stac.dataspace.copernicus.eu/v1}") String baseUrl) {
        this(baseUrl, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
    }

    CdseStacService(String baseUrl, HttpClient http) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("CDSE STAC base URL required");
        }
        URI checked = URI.create(baseUrl.trim());
        if (!"https".equalsIgnoreCase(checked.getScheme())
                || !"stac.dataspace.copernicus.eu".equalsIgnoreCase(checked.getHost())
                || (checked.getPort() != -1 && checked.getPort() != 443)
                || checked.getUserInfo() != null || checked.getQuery() != null || checked.getFragment() != null) {
            throw new IllegalArgumentException("CDSE STAC base URL must use HTTPS on stac.dataspace.copernicus.eu");
        }
        this.baseUrl = baseUrl.trim().replaceAll("/+$", "");
        this.http = http;
    }

    public record SearchResult(List<StacScene> scenes, int filteredOut, String queryUrl) {}

    /** Live search. Throws RateLimitedException (429 upstream) or IllegalStateException (unavailable). */
    public SearchResult search(double[] bbox, String from, String to, Double cloudMax, int limit) {
        double[] box = requireBbox(bbox);
        Instant t0 = requireInstant(from, "datetimeFrom");
        Instant t1 = requireInstant(to, "datetimeTo");
        if (t0.isAfter(t1)) {
            throw new IllegalArgumentException("datetimeFrom must be <= datetimeTo");
        }
        if (cloudMax != null && (cloudMax.isNaN() || cloudMax < 0.0 || cloudMax > 100.0)) {
            throw new IllegalArgumentException("cloudMax must be 0..100");
        }
        if (limit < 1 || limit > 50) {
            throw new IllegalArgumentException("limit must be 1..50");
        }
        String url = baseUrl + "/collections/" + COLLECTION + "/items"
                + "?bbox=" + box[0] + "," + box[1] + "," + box[2] + "," + box[3]
                + "&datetime=" + t0 + "/" + t1
                + "&limit=" + limit;
        String body = fetchCached(url);
        List<StacScene> scenes = new ArrayList<>();
        int filtered = 0;
        try {
            JsonNode root = mapper.readTree(body);
            JsonNode features = root.path("features");
            if (features.isArray()) {
                for (JsonNode f : features) {
                    StacScene s = normalize(f);
                    if (s == null) continue;
                    if (cloudMax != null && s.getCloudCover() != null && s.getCloudCover() > cloudMax) {
                        filtered++;
                        continue;
                    }
                    scenes.add(s);
                }
            }
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("CDSE STAC response unparseable: " + e.getMessage());
        }
        return new SearchResult(scenes, filtered, url);
    }

    /** Fetch one item by collection + ID (used by acquire-by-reference). Same retry/cache/failure contract. */
    public StacScene getItem(String collection, String itemId) {
        String coll = (collection == null || collection.isBlank()) ? COLLECTION : collection.trim();
        if (!COLLECTION.equals(coll)) {
            throw new IllegalArgumentException("collection must be " + COLLECTION);
        }
        if (itemId == null || itemId.isBlank() || itemId.length() > 256 || itemId.contains("..")) {
            throw new IllegalArgumentException("itemId required");
        }
        String url = baseUrl + "/collections/" + coll + "/items/" + java.net.URLEncoder.encode(itemId.trim(), java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20");
        String body = fetchCached(url);
        try {
            StacScene s = normalize(mapper.readTree(body));
            if (s == null) throw new IllegalStateException("CDSE STAC item unusable: " + itemId);
            return s;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("CDSE STAC item unparseable: " + e.getMessage());
        }
    }

    /** Pure normalization of one STAC Feature → scene ledger row. Null when the feature is unusable. */
    public static StacScene normalize(JsonNode f) {
        if (f == null || !f.isObject()) return null;
        String itemId = text(f.get("id"));
        if (itemId == null || itemId.isBlank()) return null;
        JsonNode props = f.path("properties");
        Instant acquired = parseInstant(text(props.get("datetime")));
        StacScene s = new StacScene();
        s.setId(UUID.randomUUID());
        s.setCollection(COLLECTION);
        s.setItemId(itemId);
        s.setAcquiredAt(acquired == null ? null : Timestamp.from(acquired));
        s.setTimePrecision("exact");
        JsonNode bbox = f.get("bbox");
        if (bbox != null && bbox.isArray() && bbox.size() >= 4) s.setBbox(bbox.toString());
        JsonNode geom = f.get("geometry");
        if (geom != null && geom.isObject()) s.setGeometry(geom.toString());
        JsonNode cloud = props.get("eo:cloud_cover");
        if (cloud != null && cloud.isNumber()) s.setCloudCover((float) cloud.asDouble());
        s.setMgrsTile(text(props.get("grid:code")));
        s.setPlatform(text(props.get("platform")));
        JsonNode assets = f.get("assets");
        if (assets != null && assets.isObject()) {
            // Visual truth-color asset (credentialed S3 JP2 in CDSE).
            JsonNode tci = assets.get("TCI_10m");
            if (tci != null) s.setVisualAsset(text(tci.get("href")));
            // Public preview + authenticated full-product download.
            JsonNode thumb = assets.get("thumbnail");
            if (thumb != null) s.setThumbnailAsset(text(thumb.get("href")));
            JsonNode product = assets.get("Product");
            if (product != null) s.setProductAsset(text(product.get("href")));
        }
        JsonNode links = f.get("links");
        if (links != null && links.isArray()) {
            for (JsonNode l : links) {
                if ("self".equals(text(l.get("rel")))) {
                    s.setSelfUrl(text(l.get("href")));
                    break;
                }
            }
        }
        s.setTileable(false);
        s.setTileableReason("Band assets are credentialed CDSE S3 JP2 (no public COG); "
                + "thumbnail is a JPEG preview, not tileable. COG tiling lands with CDSE S3 credentials.");
        s.setCreatedAt(new Timestamp(System.currentTimeMillis()));
        return s;
    }

    /** Canonical bytes hashed at acquire time for the evidence content hash. */
    public static byte[] canonicalBytes(StacScene s) {
        String canonical = "CDSE STAC collection=" + s.getCollection()
                + "\nitem=" + s.getItemId()
                + "\ndatetime=" + s.getAcquiredAt()
                + "\nbbox=" + s.getBbox()
                + "\ngeometry=" + s.getGeometry()
                + "\ncloud=" + s.getCloudCover()
                + "\nplatform=" + s.getPlatform()
                + "\nself=" + s.getSelfUrl();
        return canonical.getBytes(StandardCharsets.UTF_8);
    }

    static double[] requireBbox(double[] bbox) {
        if (bbox == null || bbox.length != 4) {
            throw new IllegalArgumentException("bbox [west,south,east,north] required");
        }
        double w = bbox[0], s = bbox[1], e = bbox[2], n = bbox[3];
        for (double v : bbox) {
            if (Double.isNaN(v) || Double.isInfinite(v)) throw new IllegalArgumentException("bbox must be finite");
        }
        if (w < -180 || e > 180 || s < -90 || n > 90 || w >= e || s >= n) {
            throw new IllegalArgumentException("bbox out of range or inverted");
        }
        return bbox;
    }

    static Instant requireInstant(String raw, String field) {
        if (raw == null || raw.isBlank()) throw new IllegalArgumentException(field + " ISO-8601 instant required");
        try {
            return Instant.parse(raw.trim());
        } catch (Exception e) {
            throw new IllegalArgumentException(field + " must be ISO-8601, e.g. 2024-06-01T00:00:00Z");
        }
    }

    private static Instant parseInstant(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return Instant.parse(raw.trim());
        } catch (Exception e) {
            return null;
        }
    }

    private static String text(JsonNode n) {
        return (n == null || n.isNull()) ? null : n.asText();
    }

    private String fetchCached(String url) {
        CacheEntry hit = cache.get(url);
        if (hit != null && System.currentTimeMillis() - hit.at() < CACHE_TTL_MS) return hit.body();
        String body = fetchWithRetry(url);
        if (cache.size() >= CACHE_MAX) cache.clear();
        cache.put(url, new CacheEntry(body, System.currentTimeMillis()));
        return body;
    }

    private synchronized String fetchWithRetry(String url) {
        // Fixed host only — url is built internally from validated parts.
        long wait = MIN_INTERVAL_MS - (System.currentTimeMillis() - lastUpstreamAt);
        if (wait > 0) {
            try {
                Thread.sleep(wait);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("CDSE STAC search interrupted");
            }
        }
        IllegalStateException last = null;
        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            try {
                String body = fetchJson(url);
                lastUpstreamAt = System.currentTimeMillis();
                return body;
            } catch (RateLimitedException e) {
                throw e;
            } catch (IllegalStateException e) {
                last = e;
                if (attempt < MAX_RETRIES) sleepBackoff(attempt);
            }
        }
        throw last != null ? last : new IllegalStateException("CDSE STAC unavailable");
    }

    /** Single HTTP attempt. Overridden in tests to simulate failures. */
    protected String fetchJson(String url) {
        try {
            HttpRequest req = HttpRequest.newBuilder(CollectorSupport.publicHttpUri(url))
                    .timeout(Duration.ofSeconds(30))
                    .header("Accept", "application/geo+json, application/json")
                    .header("User-Agent", "OSINT-Research-Tool/1.0 (CDSE STAC, fair use)")
                    .GET().build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 429) {
                throw new RateLimitedException("CDSE STAC throttled this client; wait and retry once");
            }
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new IllegalStateException("CDSE STAC HTTP " + resp.statusCode());
            }
            return resp.body() == null ? "" : resp.body();
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("CDSE STAC unreachable: " + e.getMessage());
        }
    }

    private static void sleepBackoff(int attempt) {
        try {
            Thread.sleep(1000L << (attempt - 1));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("CDSE STAC search interrupted");
        }
    }

    /** Search-response summary for API consumers. */
    public static Map<String, Object> summary(StacScene s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.getId());
        m.put("collection", s.getCollection());
        m.put("itemId", s.getItemId());
        m.put("acquiredAt", s.getAcquiredAt());
        m.put("cloudCover", s.getCloudCover());
        m.put("mgrsTile", s.getMgrsTile());
        m.put("platform", s.getPlatform());
        m.put("thumbnail", s.getThumbnailAsset());
        m.put("tileable", Boolean.TRUE.equals(s.getTileable()));
        m.put("tileableReason", s.getTileableReason());
        m.put("realImagery", true);
        return m;
    }
}
