package com.military.intelligence.service;

import com.military.intelligence.domain.TimelineEvent;
import com.military.intelligence.repository.TimelineEventRepository;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Allen-style interval relations over events. Each event's
 * time_precision expands observed_at into an interval (exact=point, day=+1d,
 * week=+7d, month=+30d); unknown precision or missing timestamps are excluded
 * with the reason stated, never defaulted. Relations: BEFORE, AFTER, OVERLAPS,
 * DURING, CONTAINS, EQUALS.
 */
@Service
public class TemporalService {

    private final TimelineEventRepository events;

    public TemporalService(TimelineEventRepository events) {
        this.events = events;
    }

    public record Interval(long start, long end) {}

    public static Interval intervalOf(TimelineEvent e) {
        if (e.getObservedAt() == null) return null;
        long s = e.getObservedAt().getTime();
        String p = e.getTimePrecision() == null ? "unknown" : e.getTimePrecision();
        return switch (p) {
            case "exact" -> new Interval(s, s);
            case "day" -> new Interval(s, s + 86_400_000L);
            case "week" -> new Interval(s, s + 7 * 86_400_000L);
            case "month" -> new Interval(s, s + 30 * 86_400_000L);
            default -> null;
        };
    }

    public static String relate(Interval a, Interval b) {
        if (a.end() < b.start()) return "BEFORE";
        if (a.start() > b.end()) return "AFTER";
        if (a.start() == b.start() && a.end() == b.end()) return "EQUALS";
        if (a.start() >= b.start() && a.end() <= b.end()) return "DURING";
        if (b.start() >= a.start() && b.end() <= a.end()) return "CONTAINS";
        return "OVERLAPS";
    }

    public Map<String, Object> relations(UUID investigationId) {
        List<TimelineEvent> all = events.findByInvestigationIdOrderByObservedAtAsc(investigationId);
        List<Map<String, Object>> rels = new ArrayList<>();
        List<Map<String, Object>> skipped = new ArrayList<>();
        List<TimelineEvent> dated = new ArrayList<>();
        for (TimelineEvent e : all) {
            if (intervalOf(e) == null) {
                skipped.add(Map.of("eventId", e.getId(), "title", e.getTitle(),
                        "reason", "missing timestamp or unknown precision — excluded, not defaulted"));
            } else {
                dated.add(e);
            }
        }
        for (int i = 0; i < dated.size(); i++) {
            for (int j = i + 1; j < dated.size(); j++) {
                TimelineEvent a = dated.get(i), b = dated.get(j);
                Map<String, Object> r = new HashMap<>();
                r.put("a", Map.of("id", a.getId(), "title", a.getTitle()));
                r.put("b", Map.of("id", b.getId(), "title", b.getTitle()));
                r.put("relation", relate(intervalOf(a), intervalOf(b)));
                rels.add(r);
            }
        }
        Map<String, Object> out = new HashMap<>();
        out.put("relations", rels);
        out.put("excluded", skipped);
        return out;
    }
}
