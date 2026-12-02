package com.military.intelligence.service.collector;

import com.military.intelligence.domain.Evidence;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Analyst-created observations: field notes, geolocation readings, interview
 * summaries the analyst types in. Always ANALYST_JUDGMENT, always attributed
 * to the authoring analyst, never auto-merged into anything.
 */
@Component
public class ObservationCollector implements EvidenceCollector {

    @Override
    public String ingestMethod() {
        return "ANALYST_CREATED";
    }

    @Override
    public Evidence collect(UUID investigationId, Map<String, Object> input) {
        String text = input.get("text") == null ? null : String.valueOf(input.get("text"));
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("Observation text is required");
        }
        if (text.length() > 20000) {
            throw new IllegalArgumentException("Observation exceeds 20000 characters");
        }
        String precision = input.get("timePrecision") == null
                ? "unknown" : String.valueOf(input.get("timePrecision"));
        if (!java.util.Set.of("exact", "day", "week", "month", "unknown").contains(precision)) {
            throw new IllegalArgumentException("timePrecision must be exact/day/week/month/unknown");
        }
        Timestamp observed = null;
        if (input.get("observedAt") != null && !String.valueOf(input.get("observedAt")).isBlank()) {
            try {
                observed = Timestamp.from(Instant.parse(String.valueOf(input.get("observedAt"))));
            } catch (Exception e) {
                throw new IllegalArgumentException("observedAt must be ISO-8601");
            }
        }
        Evidence e = new Evidence();
        e.setId(UUID.randomUUID());
        e.setInvestigationId(investigationId);
        e.setSourceType("ANALYST_OBSERVATION");
        e.setSourceUri("analyst-note");
        e.setPublisher(String.valueOf(input.getOrDefault("analyst", "analyst")));
        e.setMime("text/plain");
        e.setSha256(CollectorSupport.sha256(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        e.setIngestMethod("ANALYST_CREATED");
        e.setTransformChain("[\"analyst-created\"]");
        e.setStrength("ANALYST_JUDGMENT");
        e.setSynthetic(false);
        e.setAnalystNote(text.strip());
        e.setObservedAt(observed);
        e.setTimePrecision(precision);
        if (input.get("eventTime") != null && !String.valueOf(input.get("eventTime")).isBlank()) {
            try {
                e.setEventTime(Timestamp.from(Instant.parse(String.valueOf(input.get("eventTime")))));
            } catch (Exception ex) {
                throw new IllegalArgumentException("eventTime must be ISO-8601");
            }
        }
        e.setTemporalQuality(observed != null || e.getEventTime() != null ? "inferred" : "unknown");
        e.setCollectedAt(new Timestamp(System.currentTimeMillis()));
        return e;
    }
}
