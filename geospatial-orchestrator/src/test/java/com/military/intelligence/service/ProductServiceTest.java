package com.military.intelligence.service;

import com.military.intelligence.domain.Investigation;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;

class ProductServiceTest {

    private ProductService service() {
        var inv = Mockito.mock(
                com.military.intelligence.repository.InvestigationRepository.class);
        Investigation i = new Investigation();
        i.setId(UUID.randomUUID());
        i.setTitle("T");
        i.setQuestion("Q?");
        i.setStatus("OPEN");
        Mockito.when(inv.findById(any())).thenReturn(Optional.of(i));
        var ev = Mockito.mock(com.military.intelligence.repository.EvidenceRepository.class);
        Mockito.when(ev.findByInvestigationId(any())).thenReturn(List.of());
        var hyp = Mockito.mock(com.military.intelligence.repository.HypothesisRepository.class);
        Mockito.when(hyp.findByInvestigationId(any())).thenReturn(List.of());
        var hypSvc = Mockito.mock(HypothesisService.class);
        var gaps = Mockito.mock(com.military.intelligence.repository.CollectionGapRepository.class);
        Mockito.when(gaps.findByInvestigationId(any())).thenReturn(List.of());
        var events = Mockito.mock(com.military.intelligence.repository.TimelineEventRepository.class);
        Mockito.when(events.findByInvestigationIdOrderByObservedAtAsc(any())).thenReturn(List.of());
        var ents = Mockito.mock(com.military.intelligence.repository.ResolvedEntityRepository.class);
        Mockito.when(ents.findByInvestigationId(any())).thenReturn(List.of());
        var reqs = Mockito.mock(com.military.intelligence.repository.RequirementRepository.class);
        Mockito.when(reqs.findByInvestigationIdOrderByCodeAsc(any())).thenReturn(List.of());
        var sign = Mockito.mock(com.military.intelligence.repository.SignoffRepository.class);
        Mockito.when(sign.findByInvestigationIdOrderByCreatedAtDesc(any())).thenReturn(List.of());
        var journal = Mockito.mock(JournalService.class);
        Mockito.when(journal.list(any())).thenReturn(List.of());
        Mockito.when(journal.verify(any())).thenReturn(Map.of("valid", true, "entries", 0));
        var metrics = Mockito.mock(MetricsService.class);
        Mockito.when(metrics.investigationMetrics(any())).thenReturn(Map.of());
        return new ProductService(inv, ev, hyp, hypSvc, gaps, events, ents, reqs, sign,
                journal, metrics);
    }

    @Test
    void productHasAllSections() {
        var out = service().product(UUID.randomUUID());
        for (String k : new String[]{"investigation", "evidence", "hypotheses", "gaps",
                "events", "entities", "requirements", "signoffs", "journal",
                "journalVerify", "metrics", "reproducibility"}) {
            assertTrue(out.containsKey(k), "missing section: " + k);
        }
        assertEquals(false, out.get("evidenceTruncated"));
    }

    @Test
    void unknownInvestigationRejected() {
        var inv = Mockito.mock(com.military.intelligence.repository.InvestigationRepository.class);
        Mockito.when(inv.findById(any())).thenReturn(Optional.empty());
        var s = new ProductService(inv, Mockito.mock(com.military.intelligence.repository.EvidenceRepository.class),
                Mockito.mock(com.military.intelligence.repository.HypothesisRepository.class),
                Mockito.mock(HypothesisService.class),
                Mockito.mock(com.military.intelligence.repository.CollectionGapRepository.class),
                Mockito.mock(com.military.intelligence.repository.TimelineEventRepository.class),
                Mockito.mock(com.military.intelligence.repository.ResolvedEntityRepository.class),
                Mockito.mock(com.military.intelligence.repository.RequirementRepository.class),
                Mockito.mock(com.military.intelligence.repository.SignoffRepository.class),
                Mockito.mock(JournalService.class), Mockito.mock(MetricsService.class));
        assertThrows(IllegalArgumentException.class, () -> s.product(UUID.randomUUID()));
    }
}
