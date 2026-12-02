package com.military.intelligence.service;

import com.military.intelligence.domain.Evidence;
import com.military.intelligence.service.collector.GdeltCollector;
import com.military.intelligence.service.collector.OpenMeteoCollector;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Batch 8: collector normalization without network (live pulls verified manually). */
class CollectorLiveTest {

    @Test
    void gdeltNormalization() {
        var articles = List.of(
                Map.<String, Object>of("title", "River floods zone", "url", "https://x.test/1",
                        "domain", "x.test", "seendate", "20260615T120000Z"),
                Map.<String, Object>of("title", "  ", "url", "  "));
        var rows = GdeltCollector.normalize(UUID.randomUUID(), "flood", articles);
        assertEquals(1, rows.size());
        Evidence e = rows.get(0);
        assertEquals("REPORTED_EVENT", e.getSourceType());
        assertEquals("GDELT_PULL", e.getIngestMethod());
        assertEquals("THIRD_PARTY_REPORT", e.getStrength());
        assertFalse(e.getSynthetic());
        assertNotNull(e.getSha256());
        assertNotNull(e.getReportTime());
        assertEquals("date_only", e.getTemporalQuality());
        assertNull(GdeltCollector.parseGdeltDate("not-a-date"));
        assertThrows(IllegalArgumentException.class,
                () -> new GdeltCollector().collectMany(null, "   ", null));
        assertThrows(IllegalArgumentException.class,
                () -> new GdeltCollector().collectMany(null, "flood", "forever"));
    }

    @Test
    void weatherNormalizationAndGuards() {
        var parsed = Map.<String, Object>of("daily", Map.of(
                "time", List.of("2026-06-01", "2026-06-02"),
                "precipitation_sum", List.of(12.5, 0.0),
                "temperature_2m_max", List.of(21.0, 22.5)));
        Evidence e = OpenMeteoCollector.normalize(UUID.randomUUID(), 50.9, 6.9,
                LocalDate.parse("2026-06-01"), LocalDate.parse("2026-06-02"), parsed);
        assertEquals("CONTEXT_SERIES", e.getSourceType());
        assertTrue(e.getAnalystNote().contains("2026-06-01:p=12.5"));
        assertThrows(IllegalArgumentException.class, () -> new OpenMeteoCollector().collect(null,
                Map.of("lat", 999, "lon", 0, "startDate", "2026-06-01", "endDate", "2026-06-02")));
        assertThrows(IllegalArgumentException.class, () -> new OpenMeteoCollector().collect(null,
                Map.of("lat", 50, "lon", 0, "startDate", "2026-06-05", "endDate", "2026-06-01")));
        assertThrows(IllegalArgumentException.class, () -> OpenMeteoCollector.normalize(
                null, 0, 0, LocalDate.now(), LocalDate.now(), Map.of()));
    }
}
