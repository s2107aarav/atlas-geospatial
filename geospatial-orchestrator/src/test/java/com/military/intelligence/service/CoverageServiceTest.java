package com.military.intelligence.service;

import com.military.intelligence.domain.Evidence;
import com.military.intelligence.repository.EvidenceRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;

class CoverageServiceTest {

    private Evidence ev(String tier, String type, Long observedAt) {
        Evidence e = new Evidence();
        e.setProvenanceClass(tier);
        e.setSourceType(type);
        if (observedAt != null) e.setObservedAt(new Timestamp(observedAt));
        return e;
    }

    private CoverageService svc(Evidence... rows) {
        EvidenceRepository repo = Mockito.mock(EvidenceRepository.class);
        Mockito.when(repo.findByInvestigationId(any())).thenReturn(List.of(rows));
        return new CoverageService(repo);
    }

    @Test
    @SuppressWarnings("unchecked")
    void emptyIsBlind() {
        var out = svc().coverage(UUID.randomUUID(), 48.0, 2.0);
        var b = (Map<String, Object>) out.get("blindness");
        assertEquals("BLIND", b.get("grade"));
        assertEquals(CoverageService.METHOD, out.get("method"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void thinBeforeCovered() {
        var out = svc(ev("REAL", "SATELLITE_OPTICAL", 1_700_000_000_000L),
                ev("UNVERIFIED", "DOCUMENT", null)).coverage(UUID.randomUUID(), null, null);
        var b = (Map<String, Object>) out.get("blindness");
        assertEquals("THIN", b.get("grade"));
        assertEquals(0.5, (Double) b.get("unverifiedShare"), 1e-9);
        // No coords → no windows, blindness still served.
        assertTrue(((List<?>) out.get("revisitWindows")).isEmpty());
    }

    @Test
    void windowsAreCycleLabeled() {
        var wins = CoverageService.revisitWindows(48.0, 2.0);
        assertFalse(wins.isEmpty());
        assertTrue(wins.stream().filter(m -> m.containsKey("sensor")).allMatch(
                m -> "LOW".equals(m.get("confidence")) && "ESTIMATED-CYCLE".equals(m.get("method"))));
        assertTrue(CoverageService.revisitWindows(999.0, 2.0).isEmpty());
    }
}
