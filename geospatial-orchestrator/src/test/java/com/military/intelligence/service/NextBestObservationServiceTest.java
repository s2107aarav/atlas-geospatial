package com.military.intelligence.service;

import com.military.intelligence.domain.CollectionGap;
import com.military.intelligence.domain.Evidence;
import com.military.intelligence.domain.Hypothesis;
import com.military.intelligence.repository.CollectionGapRepository;
import com.military.intelligence.repository.EvidenceRepository;
import com.military.intelligence.repository.HypothesisRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;

class NextBestObservationServiceTest {

    private NextBestObservationService svc(List<Hypothesis> hyps, List<Evidence> evs,
                                           List<CollectionGap> gaps, Map<String, Object> matrix) {
        HypothesisRepository hypRepo = Mockito.mock(HypothesisRepository.class);
        Mockito.when(hypRepo.findByInvestigationId(any())).thenReturn(hyps);
        EvidenceRepository evRepo = Mockito.mock(EvidenceRepository.class);
        Mockito.when(evRepo.findByInvestigationId(any())).thenReturn(evs);
        CollectionGapRepository gapRepo = Mockito.mock(CollectionGapRepository.class);
        Mockito.when(gapRepo.findByInvestigationId(any())).thenReturn(gaps);
        AchService ach = Mockito.mock(AchService.class);
        Mockito.when(ach.matrix(any())).thenReturn(matrix);
        return new NextBestObservationService(hypRepo, evRepo, gapRepo, ach);
    }

    private Hypothesis hyp(String stmt) {
        Hypothesis h = new Hypothesis();
        h.setId(UUID.randomUUID());
        h.setStatement(stmt);
        h.setStatus("OPEN");
        h.setOrigin("ANALYST");
        return h;
    }

    private Evidence ev(String tier) {
        Evidence e = new Evidence();
        e.setId(UUID.randomUUID());
        e.setProvenanceClass(tier);
        return e;
    }

    @Test
    @SuppressWarnings("unchecked")
    void blindCaseWhenNoEvidence() {
        var s = svc(List.of(), List.of(), List.of(),
                Map.of("diagnosticity", List.of(), "inconsistent", Map.of(), "grid", Map.of()));
        var out = s.rank(UUID.randomUUID());
        List<Map<String, Object>> props = (List<Map<String, Object>>) out.get("proposals");
        assertEquals("BLIND", props.get(0).get("kind"));
        assertEquals("nbo/1", out.get("methodVersion"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void discriminatorOutranksGapAndVerify() {
        UUID split = UUID.randomUUID();
        Hypothesis h = hyp("Clearing expanded");
        var matrix = Map.<String, Object>of(
                "diagnosticity", List.of(Map.<String, Object>of(
                        "evidenceId", split, "ratings", List.of("C", "I"), "diagnosticity", 0.5)),
                "inconsistent", Map.of(),
                "grid", Map.of(h.getId(), Map.of(split, "C")));
        CollectionGap g = new CollectionGap();
        g.setId(UUID.randomUUID()); g.setDescription("Need S2 scene"); g.setStatus("OPEN");
        var s = svc(List.of(h), List.of(ev("UNVERIFIED")), List.of(g), matrix);
        var out = s.rank(UUID.randomUUID());
        List<Map<String, Object>> props = (List<Map<String, Object>>) out.get("proposals");
        assertEquals("DISCRIMINATE", props.get(0).get("kind"));
        assertTrue(props.stream().anyMatch(p -> "FILL_GAP".equals(p.get("kind"))));
        assertTrue(props.stream().anyMatch(p -> "VERIFY".equals(p.get("kind"))));
        // Ranks sequential from 1.
        for (int i = 0; i < props.size(); i++) {
            assertEquals(i + 1, props.get(i).get("rank"));
        }
    }
}
