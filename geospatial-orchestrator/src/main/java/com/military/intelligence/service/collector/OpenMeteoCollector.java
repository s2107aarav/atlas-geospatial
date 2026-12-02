package com.military.intelligence.service.collector;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.military.intelligence.domain.Evidence;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Open-Meteo archive (keyless, CC-BY) → CONTEXT_SERIES rows for
 * precipitation/temperature plausibility checks. Series stored compactly with
 * grid + range in the transform chain. Forecast-grade context only — never
 * evidence of ground truth.
 */
@Component
public class OpenMeteoCollector implements EvidenceCollector {

    static final String HOST = "archive-api.open-meteo.com";
    static final int MAX_DAYS = 92;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8)).build();
    private final ObjectMapper mapper = new ObjectMapper();

    @Override
    public String ingestMethod() {
        return "OPENMETEO_PULL";
    }

    @Override
    public Evidence collect(UUID investigationId, Map<String, Object> input) {
        double lat = num(input.get("lat"), "lat");
        double lon = num(input.get("lon"), "lon");
        if (lat < -90 || lat > 90 || lon < -180 || lon > 180) {
            throw new IllegalArgumentException("lat/lon out of range");
        }
        LocalDate start = date(input.get("startDate"), "startDate");
        LocalDate end = date(input.get("endDate"), "endDate");
        if (end.isBefore(start) || start.plusDays(MAX_DAYS).isBefore(end)) {
            throw new IllegalArgumentException("Date range must span 1.." + MAX_DAYS + " days");
        }
        try {
            String url = "https://" + HOST + "/v1/archive?latitude=" + lat + "&longitude=" + lon
                    + "&start_date=" + start + "&end_date=" + end
                    + "&daily=precipitation_sum,temperature_2m_max&timezone=UTC";
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(20)).GET().build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                throw new IllegalStateException("Open-Meteo HTTP " + resp.statusCode());
            }
            Map<String, Object> parsed = mapper.readValue(resp.body(),
                    new TypeReference<Map<String, Object>>() {});
            return normalize(investigationId, lat, lon, start, end, parsed);
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Open-Meteo pull failed: " + e.getMessage());
        }
    }

    /** Pure normalization, unit-tested without network. */
    @SuppressWarnings("unchecked")
    public static Evidence normalize(UUID investigationId, double lat, double lon,
                              LocalDate start, LocalDate end, Map<String, Object> parsed) {
        Map<String, Object> daily = parsed == null ? null : (Map<String, Object>) parsed.get("daily");
        if (daily == null || !(daily.get("time") instanceof List)) {
            throw new IllegalArgumentException("Open-Meteo returned no daily series");
        }
        List<Object> times = (List<Object>) daily.get("time");
        List<Object> precip = daily.get("precipitation_sum") instanceof List
                ? (List<Object>) daily.get("precipitation_sum") : List.of();
        List<Object> tmax = daily.get("temperature_2m_max") instanceof List
                ? (List<Object>) daily.get("temperature_2m_max") : List.of();
        StringBuilder series = new StringBuilder();
        for (int i = 0; i < times.size() && i < MAX_DAYS; i++) {
            if (i > 0) series.append(";");
            series.append(times.get(i)).append(":p=")
                    .append(i < precip.size() ? precip.get(i) : "?").append(",t=")
                    .append(i < tmax.size() ? tmax.get(i) : "?");
        }
        String canonical = "open-meteo " + lat + "," + lon + " " + start + ".." + end + "\n" + series;
        Evidence e = new Evidence();
        e.setId(UUID.randomUUID());
        e.setInvestigationId(investigationId);
        e.setSourceType("CONTEXT_SERIES");
        e.setSourceUri("https://" + HOST + "/v1/archive");
        e.setPublisher("Open-Meteo (CC-BY 4.0)");
        e.setMime("application/json");
        e.setSha256(CollectorSupport.sha256(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        e.setIngestMethod("OPENMETEO_PULL");
        e.setTransformChain("[\"open-meteo-archive lat=" + lat + " lon=" + lon + "\"]");
        e.setStrength("THIRD_PARTY_REPORT");
        e.setSynthetic(false);
        e.setAnalystNote(series.length() > 4000 ? series.substring(0, 4000) : series.toString());
        e.setTemporalQuality("date_only");
        e.setCollectedAt(new Timestamp(System.currentTimeMillis()));
        return e;
    }

    private static double num(Object o, String name) {
        if (o instanceof Number n) return n.doubleValue();
        try {
            return Double.parseDouble(String.valueOf(o));
        } catch (Exception e) {
            throw new IllegalArgumentException(name + " must be numeric");
        }
    }

    private static LocalDate date(Object o, String name) {
        try {
            return LocalDate.parse(String.valueOf(o));
        } catch (Exception e) {
            throw new IllegalArgumentException(name + " must be ISO yyyy-MM-dd");
        }
    }
}
