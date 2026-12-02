package com.military.intelligence.service.collector;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.military.intelligence.domain.Evidence;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * OpenStreetMap via Overpass (fair use). Fixed host, tag-key
 * allowlist, bbox span caps, 2 s client-side interval, 60 s timeout, result
 * cap with truncation noted. One evidence row per OSM element (cap 50):
 * sourceType GEO_FEATURE, ODbL publisher attribution. OSM is current-state
 * mapping with no observation timestamp — time stays unknown, honestly.
 */
@Component
public class OverpassCollector implements EvidenceCollector {

    public static final String HOST = "overpass-api.de";
    public static final String PATH = "https://overpass-api.de/api/interpreter";
    public static final Set<String> TAG_ALLOWLIST = Set.of(
            "military", "aeroway", "landuse", "building", "power",
            "industrial", "railway", "highway", "amenity");
    public static final int MAX_ELEMENTS = 50;
    public static final long MIN_INTERVAL_MS = 2000;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10)).build();
    private final ObjectMapper mapper = new ObjectMapper();
    private long lastUpstreamAt = 0;

    @Override
    public String ingestMethod() {
        return "OVERPASS_PULL";
    }

    @Override
    public Evidence collect(UUID investigationId, Map<String, Object> input) {
        throw new UnsupportedOperationException("Use collectMany for OSM pulls");
    }

    @SuppressWarnings("unchecked")
    public List<Evidence> collectMany(UUID investigationId, String bbox, List<String> tags) {
        double[] box = requireBbox(bbox);
        List<String> keys = requireTags(tags);
        String ql = buildQuery(box, keys);
        String body = fetch(ql);
        List<Map<String, Object>> elements;
        try {
            Map<String, Object> parsed = mapper.readValue(body,
                    new TypeReference<Map<String, Object>>() {});
            elements = (List<Map<String, Object>>) parsed.get("elements");
        } catch (Exception e) {
            throw new IllegalStateException("Overpass response unparseable: " + e.getMessage());
        }
        return normalize(investigationId, box, keys, elements == null ? List.of() : elements);
    }

    public static double[] requireBbox(String bbox) {
        if (bbox == null) throw new IllegalArgumentException("bbox [west,south,east,north] required");
        String[] parts = bbox.split(",");
        if (parts.length != 4) throw new IllegalArgumentException("bbox [west,south,east,north] required");
        double[] out = new double[4];
        for (int i = 0; i < 4; i++) {
            try {
                out[i] = Double.parseDouble(parts[i].trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("bbox must be numeric");
            }
            if (!Double.isFinite(out[i])) throw new IllegalArgumentException("bbox must be finite");
        }
        if (out[0] < -180 || out[2] > 180 || out[1] < -90 || out[3] > 90
                || out[0] >= out[2] || out[1] >= out[3]) {
            throw new IllegalArgumentException("bbox out of range or inverted");
        }
        if ((out[2] - out[0]) > 2.0 || (out[3] - out[1]) > 2.0) {
            throw new IllegalArgumentException("bbox span capped at 2 degrees per side (Overpass fair use)");
        }
        return out;
    }

    public static List<String> requireTags(List<String> tags) {
        if (tags == null || tags.isEmpty() || tags.size() > 4) {
            throw new IllegalArgumentException("1..4 tag keys required");
        }
        List<String> out = new ArrayList<>();
        for (String t : tags) {
            String k = t == null ? "" : t.trim().toLowerCase();
            if (!TAG_ALLOWLIST.contains(k)) {
                throw new IllegalArgumentException("tag key not allowlisted: " + t);
            }
            if (!out.contains(k)) out.add(k);
        }
        return out;
    }

    public static String buildQuery(double[] box, List<String> keys) {
        // Overpass QL bbox order is south,west,north,east.
        String bbox = box[1] + "," + box[0] + "," + box[3] + "," + box[2];
        StringBuilder sb = new StringBuilder("[out:json][timeout:60];(");
        for (String k : keys) {
            sb.append("node[\"").append(k).append("\"]")
                    .append("(").append(bbox).append(");");
            sb.append("way[\"").append(k).append("\"]")
                    .append("(").append(bbox).append(");");
        }
        sb.append(");out tags center ").append(MAX_ELEMENTS).append(";");
        return sb.toString();
    }

    private synchronized String fetch(String ql) {
        long wait = MIN_INTERVAL_MS - (System.currentTimeMillis() - lastUpstreamAt);
        if (wait > 0) {
            try {
                Thread.sleep(wait);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Overpass pull interrupted");
            }
        }
        // One retry on 5xx: Overpass 504s under load are routine. 429 is
        // never retried (back off as instructed instead).
        IllegalStateException last = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                return fetchOnce(ql);
            } catch (IllegalStateException e) {
                last = e;
                if (attempt == 1 && e.getMessage() != null && e.getMessage().matches(".*HTTP 5\\d\\d.*")) {
                    try {
                        Thread.sleep(5000);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("Overpass pull interrupted");
                    }
                } else {
                    throw e;
                }
            }
        }
        throw last;
    }

    private String fetchOnce(String ql) {
        try {
            String url = PATH + "?data=" + URLEncoder.encode(ql, StandardCharsets.UTF_8);
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(65))
                    .header("User-Agent", "OSINT-Research-Tool/1.0 (Overpass API, fair use)")
                    .GET().build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            lastUpstreamAt = System.currentTimeMillis();
            if (resp.statusCode() == 429) {
                throw new RateLimitedException("Overpass throttled this IP; wait and retry once");
            }
            if (resp.statusCode() != 200) {
                throw new IllegalStateException("Overpass HTTP " + resp.statusCode());
            }
            return resp.body() == null ? "" : resp.body();
        } catch (IllegalStateException e) {
            // includes RateLimitedException (subclass): throttling surfaces, never silenced
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Overpass pull failed: " + e.getMessage());
        }
    }

    /** Pure normalization, unit-tested without network. */
    public static List<Evidence> normalize(UUID investigationId, double[] box,
                                           List<String> keys, List<Map<String, Object>> elements) {
        List<Evidence> out = new ArrayList<>();
        boolean truncated = elements.size() > MAX_ELEMENTS;
        for (Map<String, Object> el : elements.subList(0, Math.min(elements.size(), MAX_ELEMENTS))) {
            String type = String.valueOf(el.get("type"));
            Object id = el.get("id");
            if (id == null) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> tags = el.get("tags") instanceof Map
                    ? (Map<String, Object>) el.get("tags") : Map.of();
            Evidence e = new Evidence();
            e.setId(UUID.randomUUID());
            e.setInvestigationId(investigationId);
            e.setSourceType("GEO_FEATURE");
            e.setSourceUri("https://www.openstreetmap.org/" + type + "/" + id);
            e.setPublisher("OpenStreetMap contributors");
            e.setMime("application/json");
            String name = tags.get("name") == null ? null : String.valueOf(tags.get("name"));
            Map<String, Object> matched = new LinkedHashMap<>();
            for (String k : keys) {
                if (tags.containsKey(k)) matched.put(k, String.valueOf(tags.get(k)));
            }
            String canonical = "OVERPASS bbox=" + box[0] + "," + box[1] + "," + box[2] + "," + box[3]
                    + "\ntype=" + type + "\nid=" + id + "\ntags=" + matched;
            e.setSha256(CollectorSupport.sha256(canonical.getBytes(StandardCharsets.UTF_8)));
            e.setIngestMethod("OVERPASS_PULL");
            e.setTransformChain("[\"overpass-ql\",\"element-normalize\"]");
            e.setStrength("THIRD_PARTY_REPORT");
            e.setSynthetic(false);
            // current-state mapping: no observation timestamp exists — stays unknown
            e.setTimePrecision("unknown");
            e.setCollectedAt(new Timestamp(System.currentTimeMillis()));
            String note = (name != null ? name + " — " : "") + type + "/" + id + " " + matched
                    + " (ODbL; community mapping, confirm before asserting)"
                    + (truncated ? " [result truncated at " + MAX_ELEMENTS + "]" : "");
            e.setAnalystNote(note.length() > 2000 ? note.substring(0, 2000) : note);
            out.add(e);
        }
        return out;
    }
}
