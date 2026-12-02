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
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * GDELT DOC 2.1 API (keyless) → REPORTED_EVENT rows. Articles are
 * stored verbatim (title/url/seen-date/domain) as reported speech, never
 * promoted to fact. Fixed host allowlist — no arbitrary fetching here
 * (that path stays in DocumentCollector with its SSRF guards).
 */
@Component
public class GdeltCollector implements EvidenceCollector {

    static final String HOST = "api.gdeltproject.org";
    static final int MAX_RECORDS = 20;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15)).build();
    private final ObjectMapper mapper = new ObjectMapper();

    @Override
    public String ingestMethod() {
        return "GDELT_PULL";
    }

    @Override
    public Evidence collect(UUID investigationId, Map<String, Object> input) {
        throw new UnsupportedOperationException("Use collectMany for feed pulls");
    }

    @SuppressWarnings("unchecked")
    public List<Evidence> collectMany(UUID investigationId, String query, String timespan) {
        if (query == null || query.isBlank() || query.length() > 300) {
            throw new IllegalArgumentException("GDELT query 1..300 chars required");
        }
        String span = (timespan == null || timespan.isBlank()) ? "7d" : timespan.trim();
        if (!span.matches("\\d+[hd]")) {
            throw new IllegalArgumentException("timespan like 24h or 7d");
        }
        try {
            String url = "https://" + HOST + "/api/v2/doc/doc?query="
                    + URLEncoder.encode(query.trim(), StandardCharsets.UTF_8)
                    + "&mode=artlist&format=json&maxrecords=" + MAX_RECORDS
                    + "&timespan=" + span + "&sort=datedesc";
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(45))
                    .header("User-Agent", "OSINT-Research-Tool/1.0 (GDELT DOC API, fair use)")
                    .GET().build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 429) {
                // GDELT throttles aggressively (1 req / 5s, harder on bursts).
                // Surface as 429 with guidance, never as empty success.
                throw new RateLimitedException("GDELT rate-limited this IP; wait a minute and retry once");
            }
            if (resp.statusCode() != 200) {
                throw new IllegalStateException("GDELT HTTP " + resp.statusCode());
            }
            Map<String, Object> parsed = mapper.readValue(resp.body(),
                    new TypeReference<Map<String, Object>>() {});
            return normalize(investigationId, query.trim(), (List<Map<String, Object>>) parsed.get("articles"));
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("GDELT pull failed: " + e.getMessage());
        }
    }

    /** Pure normalization, unit-tested without network. */
    public static List<Evidence> normalize(UUID investigationId, String query, List<Map<String, Object>> articles) {
        List<Evidence> out = new ArrayList<>();
        if (articles == null) return out;
        for (Map<String, Object> a : articles.subList(0, Math.min(articles.size(), MAX_RECORDS))) {
            String title = str(a.get("title"));
            String url = str(a.get("url"));
            if ((title == null || title.isBlank()) && (url == null || url.isBlank())) continue;
            Evidence e = new Evidence();
            e.setId(UUID.randomUUID());
            e.setInvestigationId(investigationId);
            e.setSourceType("REPORTED_EVENT");
            e.setSourceUri(url);
            // external domain string: cap to the VARCHAR(256) column, never 500 on write
            String domain = str(a.get("domain"));
            e.setPublisher(domain != null && domain.length() > 250 ? domain.substring(0, 250) : domain);
            e.setMime("application/json");
            String canonical = "GDELT DOC query=" + query + "\ntitle=" + title + "\nurl=" + url
                    + "\nseendate=" + str(a.get("seendate")) + "\nsocialimage=" + str(a.get("socialimage"));
            e.setSha256(CollectorSupport.sha256(canonical.getBytes(StandardCharsets.UTF_8)));
            e.setIngestMethod("GDELT_PULL");
            e.setTransformChain("[\"gdelt-doc-artlist\"]");
            e.setStrength("THIRD_PARTY_REPORT");
            e.setSynthetic(false);
            e.setAnalystNote(title != null && title.length() > 2000 ? title.substring(0, 2000) : title);
            e.setReportTime(parseGdeltDate(str(a.get("seendate"))));
            e.setTemporalQuality(e.getReportTime() != null ? "date_only" : "unknown");
            e.setCollectedAt(new Timestamp(System.currentTimeMillis()));
            out.add(e);
        }
        return out;
    }

    public static java.sql.Timestamp parseGdeltDate(String seendate) {
        // GDELT seendate: yyyyMMddTHHmmssZ
        if (seendate == null || seendate.isBlank()) return null;
        try {
            java.time.format.DateTimeFormatter f =
                    java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
                            .withZone(java.time.ZoneOffset.UTC);
            return Timestamp.from(java.time.Instant.from(f.parse(seendate.trim())));
        } catch (Exception e) {
            return null;
        }
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
