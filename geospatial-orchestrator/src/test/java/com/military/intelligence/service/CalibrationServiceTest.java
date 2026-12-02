package com.military.intelligence.service;

import com.military.intelligence.domain.RelevanceVerdict;
import com.military.intelligence.repository.RelevanceVerdictRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;

class CalibrationServiceTest {

    private CalibrationService svc(List<RelevanceVerdict> rows) {
        RelevanceVerdictRepository repo = Mockito.mock(RelevanceVerdictRepository.class);
        Mockito.when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        Mockito.when(repo.findAll()).thenReturn(rows);
        return new CalibrationService(repo);
    }

    private RelevanceVerdict v(float score, boolean rel) {
        RelevanceVerdict r = new RelevanceVerdict();
        r.setScoreAtVerdict(score);
        r.setRelevant(rel);
        return r;
    }

    @Test
    void bandsAndUncalibratedFlag() {
        var s = svc(List.of());
        assertEquals("HIGH", s.reliability(0.9).get("band"));
        assertEquals("MEDIUM", s.reliability(0.7).get("band"));
        assertEquals("LOW", s.reliability(0.2).get("band"));
        assertEquals(false, s.reliability(0.9).get("calibrated"));
        assertNull(s.reliability(0.9).get("interval"));
    }

    @Test
    void badVerdictsRejected() {
        var s = svc(List.of());
        assertThrows(IllegalArgumentException.class,
                () -> s.record("q", "f", 1.5, true, "a"));
        assertThrows(IllegalArgumentException.class,
                () -> s.record("", "f", 0.5, true, "a"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void eceFromStoredRowsOnly() {
        var s = svc(List.of(v(0.9f, true), v(0.85f, true), v(0.3f, false), v(0.4f, true)));
        var e = s.ece();
        assertEquals(4, e.get("n"));
        assertEquals(0.75, (Double) e.get("accuracy"), 1e-9);
        var bands = (List<Map<String, Object>>) e.get("bands");
        assertEquals(2, bands.size());
    }

    @Test
    void eceEmptyHonest() {
        var e = svc(List.of()).ece();
        assertEquals(0, e.get("n"));
        assertNull(e.get("accuracy"));
    }
}
