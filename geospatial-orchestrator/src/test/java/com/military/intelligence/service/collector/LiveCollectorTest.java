package com.military.intelligence.service.collector;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LiveCollectorTest {

    @Test
    void overpassValidation() {
        assertThrows(IllegalArgumentException.class,
                () -> OverpassCollector.requireBbox(null));
        assertThrows(IllegalArgumentException.class,
                () -> OverpassCollector.requireBbox("13.0,52.3"));
        assertThrows(IllegalArgumentException.class,
                () -> OverpassCollector.requireBbox("13.8,52.3,13.0,52.7"));
        assertThrows(IllegalArgumentException.class,
                () -> OverpassCollector.requireBbox("0,0,10,10")); // span cap
        double[] box = OverpassCollector.requireBbox("13.0,52.3,13.8,52.7");
        assertEquals(13.0, box[0]);

        assertThrows(IllegalArgumentException.class,
                () -> OverpassCollector.requireTags(List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> OverpassCollector.requireTags(List.of("shop")));
        assertEquals(List.of("military"),
                OverpassCollector.requireTags(List.of("Military")));

        String ql = OverpassCollector.buildQuery(box, List.of("military"));
        assertTrue(ql.contains("node[\"military\"](52.3,13.0,52.7,13.8)"));
        assertTrue(ql.contains("way[\"military\"]"));
        assertTrue(ql.contains("out tags center 50"));
    }

    @Test
    void overpassNormalizeRealShape() {
        // element shape verified live 2026-09-06 (Berlin bunker node)
        Map<String, Object> el = Map.of(
                "type", "node", "id", 294503248,
                "lat", 52.4879449, "lon", 13.4220093,
                "tags", Map.of("military", "bunker", "building", "bunker",
                        "note", "Splitterschutzzelle"));
        var rows = OverpassCollector.normalize(UUID.randomUUID(),
                new double[]{13.0, 52.3, 13.8, 52.7}, List.of("military"), List.of(el));
        assertEquals(1, rows.size());
        var e = rows.get(0);
        assertEquals("GEO_FEATURE", e.getSourceType());
        assertEquals("https://www.openstreetmap.org/node/294503248", e.getSourceUri());
        assertEquals("OpenStreetMap contributors", e.getPublisher());
        assertEquals("OVERPASS_PULL", e.getIngestMethod());
        assertEquals("unknown", e.getTimePrecision());
        assertNotNull(e.getSha256());
        assertTrue(e.getAnalystNote().contains("ODbL"));
    }

    @Test
    void overpassTruncates() {
        var els = new java.util.ArrayList<Map<String, Object>>();
        for (int i = 0; i < 60; i++) {
            els.add(Map.of("type", "node", "id", i, "tags", Map.of("military", "x")));
        }
        var rows = OverpassCollector.normalize(UUID.randomUUID(),
                new double[]{13.0, 52.3, 13.8, 52.7}, List.of("military"), els);
        assertEquals(50, rows.size());
        assertTrue(rows.get(0).getAnalystNote().contains("truncated"));
    }

    @Test
    void firmsValidationAndKeyGate() {
        assertEquals("world", FirmsCollector.requireArea("world"));
        assertThrows(IllegalArgumentException.class,
                () -> FirmsCollector.requireArea("13.0,52.3"));
        assertThrows(IllegalArgumentException.class,
                () -> FirmsCollector.requireArea("13.8,52.3,13.0,52.7"));
        assertEquals("2024-06-09", FirmsCollector.requireDate("2024-06-09"));
        assertThrows(IllegalArgumentException.class,
                () -> FirmsCollector.requireDate("09/06/2024"));
        // no FIRMS_MAP_KEY in test env → explicit unavailable, never empty
        assertThrows(IllegalStateException.class, FirmsCollector::mapKey);
    }

    @Test
    void firmsNormalizeCsv() {
        String csv = "latitude,longitude,acq_date,acq_time,confidence,bright_ti4\n"
                + "52.5000,13.4000,2024-06-09,1030,h,320.5\n"
                + "52.5100,13.4100,2024-06-09,1030,n,290.0\n";
        var rows = FirmsCollector.normalize(UUID.randomUUID(), "VIIRS_SNPP_NRT", csv);
        assertEquals(2, rows.size());
        var e = rows.get(0);
        assertEquals("THERMAL_ANOMALY", e.getSourceType());
        assertEquals("NASA FIRMS", e.getPublisher());
        assertEquals("FIRMS_PULL", e.getIngestMethod());
        assertEquals("day", e.getTimePrecision());
        assertTrue(e.getAnalystNote().contains("52.5000"));
        assertTrue(e.getAnalystNote().contains("VIIRS_SNPP_NRT"));
        assertEquals(0, FirmsCollector.normalize(UUID.randomUUID(), "VIIRS_SNPP_NRT",
                "latitude,longitude,acq_date\n").size()); // header-only = no hotspots
        assertThrows(IllegalStateException.class, () -> FirmsCollector.normalize(
                UUID.randomUUID(), "VIIRS_SNPP_NRT", "latitude,longitude\n1.0\nxx\n"));
        assertThrows(IllegalStateException.class, () -> FirmsCollector.normalize(
                UUID.randomUUID(), "VIIRS_SNPP_NRT", "foo,bar\n1,2\n"));
    }
}
