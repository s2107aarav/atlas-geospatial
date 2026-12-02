package com.military.intelligence.service;

import com.military.intelligence.domain.TimelineEvent;
import org.junit.jupiter.api.Test;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class TemporalContradictionServiceTest {

    private static final long DAY = 86_400_000L;
    private static final long T0 = 1_714_000_000_000L;

    private static TimelineEvent evt(String title, Long at, String prec) {
        TimelineEvent e = new TimelineEvent();
        e.setId(UUID.randomUUID());
        e.setTitle(title);
        e.setObservedAt(at == null ? null : new Timestamp(at));
        e.setTimePrecision(prec);
        return e;
    }

    private static TemporalContradictionService.EvPoint pt(Long t, Double lat, Double lon,
                                                           Long evt, Long rep, String pub) {
        return new TemporalContradictionService.EvPoint(
                UUID.randomUUID(), t, lat, lon, evt, rep, pub);
    }

    private static Map<String, Object> ent(String kind, String name) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", UUID.randomUUID());
        m.put("kind", kind);
        m.put("name", name);
        return m;
    }

    private TemporalContradictionService svc() {
        return new TemporalContradictionService();
    }

    @Test
    void coverageMismatchWhenAllObservationsOutside() {
        TimelineEvent e = evt("Clearing appears", T0, "day");
        var p1 = pt(T0 + 30 * DAY, null, null, null, null, "A");
        var p2 = pt(T0 + 31 * DAY, null, null, null, null, "B");
        var data = new TemporalContradictionService.CaseData(
                List.of(e), Map.of(e.getId(), List.of(p1.evidenceId(), p2.evidenceId())),
                Map.of(p1.evidenceId(), p1, p2.evidenceId(), p2),
                List.of(), Map.of());
        var out = svc().analyze(data);
        assertEquals(1, out.size());
        assertEquals("COVERAGE_MISMATCH", out.get(0).type());
        assertEquals("OPEN", out.get(0).status());
        assertTrue(out.get(0).explanation().contains("outside"));
    }

    @Test
    void noCoverageFindingWhenObservationInside() {
        TimelineEvent e = evt("Clearing appears", T0, "month");
        var p = pt(T0 + 5 * DAY, null, null, null, null, "A");
        var data = new TemporalContradictionService.CaseData(
                List.of(e), Map.of(e.getId(), List.of(p.evidenceId())),
                Map.of(p.evidenceId(), p), List.of(), Map.of());
        assertTrue(svc().analyze(data).stream()
                .noneMatch(f -> f.type().equals("COVERAGE_MISMATCH")));
    }

    @Test
    void impossibleColocationForFacility() {
        var ent = ent("FACILITY", "Quarry");
        UUID eid = (UUID) ent.get("id");
        var p1 = pt(T0, 52.5, 13.4, null, null, "A");
        var p2 = pt(T0 + 6 * 3600_000L, 19.0, -155.0, null, null, "B");
        var data = new TemporalContradictionService.CaseData(
                List.of(), Map.of(),
                Map.of(p1.evidenceId(), p1, p2.evidenceId(), p2),
                List.of(ent),
                Map.of(eid, List.of(p1.evidenceId(), p2.evidenceId())));
        var out = svc().analyze(data);
        assertEquals(1, out.size());
        assertEquals("IMPOSSIBLE_COLOCATION", out.get(0).type());
        assertTrue(((Number) out.get(0).inputs().get("km")).doubleValue() > 1000);
    }

    @Test
    void vesselsExemptFromColocation() {
        var ent = ent("VESSEL", "Carrier");
        UUID eid = (UUID) ent.get("id");
        var p1 = pt(T0, 52.5, 13.4, null, null, "A");
        var p2 = pt(T0 + 6 * 3600_000L, 19.0, -155.0, null, null, "B");
        var data = new TemporalContradictionService.CaseData(
                List.of(), Map.of(),
                Map.of(p1.evidenceId(), p1, p2.evidenceId(), p2),
                List.of(ent),
                Map.of(eid, List.of(p1.evidenceId(), p2.evidenceId())));
        assertTrue(svc().analyze(data).isEmpty());
    }

    @Test
    void reportBeforeEventFlagged() {
        var p = pt(T0, null, null, T0 + 10 * DAY, T0, "Tabloid");
        var data = new TemporalContradictionService.CaseData(
                List.of(), Map.of(), Map.of(p.evidenceId(), p), List.of(), Map.of());
        var out = svc().analyze(data);
        assertEquals(1, out.size());
        assertEquals("REPORT_BEFORE_EVENT", out.get(0).type());
    }

    @Test
    void sharedEvidenceSplitFlagged() {
        TimelineEvent a = evt("Phase one", T0, "day");
        TimelineEvent b = evt("Phase two", T0 + 30 * DAY, "day");
        var p = pt(T0, null, null, null, null, "A");
        var data = new TemporalContradictionService.CaseData(
                List.of(a, b),
                Map.of(a.getId(), List.of(p.evidenceId()), b.getId(), List.of(p.evidenceId())),
                Map.of(p.evidenceId(), p), List.of(), Map.of());
        var out = svc().analyze(data);
        assertTrue(out.stream().anyMatch(f -> f.type().equals("SHARED_EVIDENCE_SPLIT")));
    }

    @Test
    void findingsAreDeterministicAndAlwaysOpen() {
        TimelineEvent e = evt("X", T0, "day");
        var p = pt(T0 + 30 * DAY, null, null, null, null, "A");
        var data = new TemporalContradictionService.CaseData(
                List.of(e), Map.of(e.getId(), List.of(p.evidenceId())),
                Map.of(p.evidenceId(), p), List.of(), Map.of());
        var r1 = svc().analyze(data);
        var r2 = svc().analyze(data);
        assertEquals(r1.get(0).id(), r2.get(0).id());
        assertTrue(r1.stream().allMatch(f -> f.status().equals("OPEN")));
        // no status-mutation API exists on the service: findings vanish only
        // when the underlying evidence/events are corrected by the analyst
        assertTrue(java.util.Arrays.stream(TemporalContradictionService.class.getDeclaredMethods())
                .noneMatch(m -> m.getName().startsWith("set") || m.getName().startsWith("resolve")));
    }

    @Test
    void emptyCaseYieldsNothing() {
        var data = new TemporalContradictionService.CaseData(
                List.of(), Map.of(), Map.of(), List.of(), Map.of());
        assertTrue(svc().analyze(data).isEmpty());
    }
}
