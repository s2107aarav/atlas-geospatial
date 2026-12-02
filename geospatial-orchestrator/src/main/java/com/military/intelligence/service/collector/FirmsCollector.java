package com.military.intelligence.service.collector;

import com.military.intelligence.domain.Evidence;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * NASA FIRMS active-fire detections (authoritative thermal
 * anomalies for corroboration). Real code path, key-gated: without
 * FIRMS_MAP_KEY (free at firms.modaps.eosdis.nasa.gov/api) every call
 * fails explicitly as unavailable — never as empty success.
 * Rows capped (200) with truncation noted; CSV parsed purely (tested).
 */
@Component
public class FirmsCollector implements EvidenceCollector {

    public static final String HOST = "firms.modaps.eosdis.nasa.gov";
    public static final Set<String> SOURCES = Set.of(
            "VIIRS_SNPP_NRT", "VIIRS_NOAA20_NRT", "VIIRS_NOAA21_NRT",
            "MODIS_NRT", "LANDSAT_NRT");
    public static final int MAX_ROWS = 200;
    public static final int MAX_DAYS = 5;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10)).build();

    @Override
    public String ingestMethod() {
        return "FIRMS_PULL";
    }

    @Override
    public Evidence collect(UUID investigationId, Map<String, Object> input) {
        throw new UnsupportedOperationException("Use collectMany for FIRMS pulls");
    }

    public static String mapKey() {
        String k = System.getenv("FIRMS_MAP_KEY");
        if (k == null || k.isBlank()) {
            throw new IllegalStateException(
                    "FIRMS MAP_KEY not configured (free at firms.modaps.eosdis.nasa.gov/api "
                    + "-> set FIRMS_MAP_KEY). Thermal corroboration unavailable, not empty.");
        }
        return k.trim();
    }

    public List<Evidence> collectMany(UUID investigationId, String area, String source,
                                      int dayRange, String date) {
        String key = mapKey();
        String src = source == null ? "VIIRS_SNPP_NRT" : source.trim();
        if (!SOURCES.contains(src)) {
            throw new IllegalArgumentException("FIRMS source must be one of " + SOURCES);
        }
        String bbox = requireArea(area);
        if (dayRange < 1 || dayRange > MAX_DAYS) {
            throw new IllegalArgumentException("dayRange must be 1.." + MAX_DAYS);
        }
        String day = date == null ? null : requireDate(date);
        try {
            String url = "https://" + HOST + "/api/area/csv/" + key + "/" + src + "/"
                    + bbox + "/" + dayRange + (day == null ? "" : "/" + day);
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(45))
                    .header("User-Agent", "OSINT-Research-Tool/1.0 (FIRMS API, fair use)")
                    .GET().build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 429) {
                throw new RateLimitedException("FIRMS throttled this key; wait and retry once");
            }
            if (resp.statusCode() != 200) {
                throw new IllegalStateException("FIRMS HTTP " + resp.statusCode());
            }
            return normalize(investigationId, src, resp.body());
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("FIRMS pull failed: " + e.getMessage());
        }
    }

    public static String requireArea(String area) {
        if (area == null || area.isBlank()) throw new IllegalArgumentException("area bbox or 'world' required");
        if ("world".equalsIgnoreCase(area.trim())) return "world";
        String[] parts = area.split(",");
        if (parts.length != 4) throw new IllegalArgumentException("area must be west,south,east,north or 'world'");
        try {
            double w = Double.parseDouble(parts[0].trim());
            double s = Double.parseDouble(parts[1].trim());
            double e = Double.parseDouble(parts[2].trim());
            double n = Double.parseDouble(parts[3].trim());
            if (w < -180 || e > 180 || s < -90 || n > 90 || w >= e || s >= n) {
                throw new IllegalArgumentException("area out of range or inverted");
            }
            return w + "," + s + "," + e + "," + n;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("area must be numeric");
        }
    }

    public static String requireDate(String date) {
        try {
            return LocalDate.parse(date.trim()).toString();
        } catch (Exception e) {
            throw new IllegalArgumentException("date must be ISO yyyy-MM-dd");
        }
    }

    /** Pure CSV normalization, unit-tested without network. Header-mapped. */
    public static List<Evidence> normalize(UUID investigationId, String source, String csv) {
        List<Evidence> out = new ArrayList<>();
        if (csv == null || csv.isBlank()) return out;
        String[] lines = csv.split("\n");
        if (lines.length < 2) return out;
        String[] header = lines[0].trim().toLowerCase().split(",");
        int lat = idx(header, "latitude"), lon = idx(header, "longitude");
        int dt = idx(header, "acq_date"), tm = idx(header, "acq_time");
        int conf = idx(header, "confidence"), bright = idx(header, "bright_ti4");
        if (lat < 0 || lon < 0) throw new IllegalStateException("FIRMS CSV lacks lat/lon columns");
        boolean truncated = lines.length - 1 > MAX_ROWS;
        int skipped = 0;
        for (String line : java.util.Arrays.asList(lines).subList(1, Math.min(lines.length, MAX_ROWS + 1))) {
            if (line.isBlank()) continue;
            String[] c = line.split(",", -1);
            try {
                double la = Double.parseDouble(c[lat].trim());
                double lo = Double.parseDouble(c[lon].trim());
                Evidence e = new Evidence();
                e.setId(UUID.randomUUID());
                e.setInvestigationId(investigationId);
                e.setSourceType("THERMAL_ANOMALY");
                e.setSourceUri("https://firms.modaps.eosdis.nasa.gov/");
                e.setPublisher("NASA FIRMS");
                e.setMime("text/csv");
                String canonical = "FIRMS " + source + "\n" + line.trim();
                e.setSha256(CollectorSupport.sha256(canonical.getBytes(StandardCharsets.UTF_8)));
                e.setIngestMethod("FIRMS_PULL");
                e.setTransformChain("[\"firms-area-csv\",\"hotspot-normalize\"]");
                e.setStrength("DIRECT_OBSERVATION");
                e.setSynthetic(false);
                String note = String.format(java.util.Locale.US,
                        "hotspot %.4f,%.4f", la, lo);
                if (dt >= 0 && dt < c.length && !c[dt].isBlank()) {
                    note += " acq=" + c[dt].trim() + (tm >= 0 && tm < c.length ? "T" + c[tm].trim() : "");
                    e.setTimePrecision("day");
                } else {
                    e.setTimePrecision("unknown");
                }
                if (conf >= 0 && conf < c.length && !c[conf].isBlank()) note += " conf=" + c[conf].trim();
                if (bright >= 0 && bright < c.length && !c[bright].isBlank()) note += " bright=" + c[bright].trim();
                note += " [" + source + "]" + (truncated ? " [capped at " + MAX_ROWS + "]" : "");
                e.setAnalystNote(note);
                e.setCollectedAt(new Timestamp(System.currentTimeMillis()));
                out.add(e);
            } catch (NumberFormatException | ArrayIndexOutOfBoundsException ex) {
                skipped++;
            }
        }
        if (out.isEmpty() && skipped > 0) {
            // An empty result must mean "no hotspots", never "parse broke".
            throw new IllegalStateException("FIRMS CSV unparseable (" + skipped + " bad rows)");
        }
        return out;
    }

    private static int idx(String[] header, String name) {
        for (int i = 0; i < header.length; i++) {
            if (header[i].trim().equals(name)) return i;
        }
        return -1;
    }
}
