package com.military.intelligence.service.collector;

import com.military.intelligence.domain.Evidence;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.sql.Timestamp;
import java.util.Map;
import java.util.UUID;

/**
 * Public documents: pasted text and/or a fetched public URL (news, NGO bulletins,
 * filings). Fetches use pinned public addresses, a 2 MB cap, and text formats.
 * Pasted analyst prose without a URL is ANALYST_JUDGMENT only if explicitly
 * authored as such (see observation collector); otherwise THIRD_PARTY_REPORT.
 */
@Component
public class DocumentCollector implements EvidenceCollector {

    public static final long MAX_FETCH_BYTES = 2L * 1024 * 1024;
    /** Pasted text cap: the note truncates at 4k, but the hash input must be bounded too. */
    public static final int MAX_PASTED_CHARS = 200_000;
    /** Publisher maps to VARCHAR(256): reject, don't truncate analyst input. */
    public static final int MAX_PUBLISHER_CHARS = 256;

    @Override
    public String ingestMethod() {
        return "DOCUMENT_INTAKE";
    }

    @Override
    public Evidence collect(UUID investigationId, Map<String, Object> input) {
        String text = str(input.get("text"));
        String url = str(input.get("sourceUrl"));
        if ((text == null || text.isBlank()) && (url == null || url.isBlank())) {
            throw new IllegalArgumentException("Document intake needs pasted text and/or a public sourceUrl");
        }
        if (text != null && text.length() > MAX_PASTED_CHARS) {
            throw new IllegalArgumentException("Pasted text exceeds 200,000 chars");
        }
        String publisher = str(input.get("publisher"));
        if (publisher != null && publisher.length() > MAX_PUBLISHER_CHARS) {
            throw new IllegalArgumentException("Publisher exceeds 256 chars");
        }
        StringBuilder content = new StringBuilder();
        String mime = "text/plain";
        String fetchedFrom = null;
        if (url != null && !url.isBlank()) {
            URI target = CollectorSupport.publicHttpUri(url.trim());
            fetchedFrom = target.toString();
            try {
                record Fetched(String url, String mime, byte[] bytes) {}
                Fetched fetched = PublicHttpFetch.get(target, "GET", null, (finalUri, response) -> {
                    if (response.getCode() < 200 || response.getCode() >= 300) {
                        throw new IllegalArgumentException("URL fetch returned HTTP " + response.getCode());
                    }
                    String ct = response.getFirstHeader("Content-Type") == null ? "application/octet-stream"
                            : response.getFirstHeader("Content-Type").getValue().toLowerCase();
                    if (!ct.startsWith("text/") && !ct.contains("json") && !ct.contains("xml")) {
                        throw new IllegalArgumentException("URL must contain text; binary PDF extraction is unavailable");
                    }
                    var entity = response.getEntity();
                    if (entity == null) throw new IllegalArgumentException("URL response has no content");
                    if (entity.getContentLength() > MAX_FETCH_BYTES) throw new IllegalArgumentException("URL content exceeds 2MB fetch cap");
                    return new Fetched(finalUri.toString(), ct.split(";")[0].trim(),
                            PublicHttpFetch.readBounded(entity.getContent(), (int) MAX_FETCH_BYTES));
                });
                fetchedFrom = fetched.url();
                mime = fetched.mime();
                content.append(new String(fetched.bytes(), java.nio.charset.StandardCharsets.UTF_8).replace("\u0000", ""));
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalArgumentException("URL fetch failed: " + e.getMessage());
            }
        }
        if (text != null && !text.isBlank()) {
            if (content.length() > 0) content.append("\n\n--- analyst-pasted excerpt ---\n");
            content.append(text.strip().replace("\u0000", ""));
        }
        byte[] canonical = content.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Evidence e = new Evidence();
        e.setId(UUID.randomUUID());
        e.setInvestigationId(investigationId);
        e.setSourceType("DOCUMENT");
        e.setSourceUri(fetchedFrom != null ? fetchedFrom : "pasted-text");
        e.setPublisher(publisher);
        e.setMime(mime);
        e.setReportTime(parseTime(str(input.get("reportTime"))));
        e.setTemporalQuality(e.getReportTime() != null ? "date_only" : "unknown");        e.setSha256(CollectorSupport.sha256(canonical));
        e.setIngestMethod(fetchedFrom != null ? "URL_FETCH" : "DOCUMENT_INTAKE");
        e.setTransformChain("[\"document-intake\"]");
        e.setStrength("THIRD_PARTY_REPORT");
        e.setSynthetic(false);
        e.setAnalystNote(truncate(content.toString(), 4000));
        e.setCollectedAt(new Timestamp(System.currentTimeMillis()));
        e.setTimePrecision("unknown");
        return e;
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    static java.sql.Timestamp parseTime(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return java.sql.Timestamp.from(java.time.Instant.parse(raw.trim()));
        } catch (Exception e) {
            throw new IllegalArgumentException("reportTime must be ISO-8601");
        }
    }

    private static String truncate(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n) + "…[truncated]";
    }
}
