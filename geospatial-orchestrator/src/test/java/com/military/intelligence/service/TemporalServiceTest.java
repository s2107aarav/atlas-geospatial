package com.military.intelligence.service;

import com.military.intelligence.domain.TimelineEvent;
import com.military.intelligence.repository.TimelineEventRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class TemporalServiceTest {

    private TimelineEvent ev(String title, long at, String precision) {
        TimelineEvent e = new TimelineEvent();
        e.setId(UUID.randomUUID());
        e.setTitle(title);
        e.setObservedAt(at < 0 ? null : new Timestamp(at));
        e.setTimePrecision(precision);
        return e;
    }

    private TemporalService service(TimelineEvent... events) {
        var repo = Mockito.mock(TimelineEventRepository.class);
        Mockito.when(repo.findByInvestigationIdOrderByObservedAtAsc(
                Mockito.any())).thenReturn(List.of(events));
        return new TemporalService(repo);
    }

    @Test
    void intervalExpansion() {
        long t = 1_700_000_000_000L;
        assertNotNull(TemporalService.intervalOf(ev("a", t, "exact")));
        assertEquals(86_400_000L,
                TemporalService.intervalOf(ev("a", t, "day")).end()
                - TemporalService.intervalOf(ev("a", t, "day")).start());
        assertNull(TemporalService.intervalOf(ev("a", t, "unknown")));
        assertNull(TemporalService.intervalOf(ev("a", -1, "day")));
    }

    @Test
    void allenRelations() {
        long t = 1_700_000_000_000L, d = 86_400_000L;
        var svc = service(
                ev("march", t, "month"),
                ev("june-day", t + 90 * d, "day"),
                ev("june-week", t + 90 * d, "week"),
                ev("undated", -1, "day"));
        var out = svc.relations(UUID.randomUUID());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rels = (List<Map<String, Object>>) out.get("relations");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> skipped = (List<Map<String, Object>>) out.get("excluded");
        // march(30d span starting t) BEFORE june-day; june-day DURING june-week.
        assertTrue(rels.stream().anyMatch(r -> r.get("relation").equals("BEFORE")));
        assertTrue(rels.stream().anyMatch(r -> r.get("relation").equals("DURING")));
        assertEquals(1, skipped.size());
        assertTrue(skipped.get(0).get("reason").toString().contains("excluded"));
    }
}
