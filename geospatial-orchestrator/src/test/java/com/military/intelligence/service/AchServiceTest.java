package com.military.intelligence.service;

import com.military.intelligence.domain.AchCell;
import com.military.intelligence.domain.Evidence;
import com.military.intelligence.domain.Hypothesis;
import com.military.intelligence.repository.AchCellRepository;
import com.military.intelligence.repository.EvidenceRepository;
import com.military.intelligence.repository.HypothesisRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;

class AchServiceTest {

    private AchService svc(UUID h1, UUID h2, UUID evSplit, UUID evAgree) {
        HypothesisRepository hypRepo = Mockito.mock(HypothesisRepository.class);
        Hypothesis a = new Hypothesis(); a.setId(h1);
        Hypothesis b = new Hypothesis(); b.setId(h2);
        Mockito.when(hypRepo.findById(h1)).thenReturn(Optional.of(a));
        Mockito.when(hypRepo.findById(h2)).thenReturn(Optional.of(b));
        Mockito.when(hypRepo.findByInvestigationId(any())).thenReturn(List.of(a, b));

        EvidenceRepository evRepo = Mockito.mock(EvidenceRepository.class);
        Mockito.when(evRepo.findById(any())).thenReturn(Optional.of(new Evidence()));

        AchCellRepository cells = Mockito.mock(AchCellRepository.class);
        Mockito.when(cells.save(any())).thenAnswer(i -> i.getArgument(0));
        AchCell s1 = cell(h1, evSplit, "C");
        AchCell s2 = cell(h2, evSplit, "I");
        AchCell a1 = cell(h1, evAgree, "C");
        AchCell a2 = cell(h2, evAgree, "C");
        Mockito.when(cells.findByHypothesisId(h1)).thenReturn(List.of(s1, a1));
        Mockito.when(cells.findByHypothesisId(h2)).thenReturn(List.of(s2, a2));
        return new AchService(cells, hypRepo, evRepo);
    }

    private AchCell cell(UUID h, UUID e, String r) {
        AchCell c = new AchCell();
        c.setHypothesisId(h); c.setEvidenceId(e); c.setRating(r);
        return c;
    }

    @Test
    void badRatingRejected() {
        UUID h1 = UUID.randomUUID(), h2 = UUID.randomUUID();
        var s = svc(h1, h2, UUID.randomUUID(), UUID.randomUUID());
        assertThrows(IllegalArgumentException.class,
                () -> s.rate(h1, UUID.randomUUID(), "MAYBE", null, "a"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void splitEvidenceRanksAboveAgreement() {
        UUID h1 = UUID.randomUUID(), h2 = UUID.randomUUID();
        UUID evSplit = UUID.randomUUID(), evAgree = UUID.randomUUID();
        var s = svc(h1, h2, evSplit, evAgree);
        var m = s.matrix(UUID.randomUUID());
        List<Map<String, Object>> ranked = (List<Map<String, Object>>) m.get("diagnosticity");
        assertEquals(evSplit, ranked.get(0).get("evidenceId"));
        assertTrue((Double) ranked.get(0).get("diagnosticity") > (Double) ranked.get(1).get("diagnosticity"));
        Map<UUID, Boolean> inc = (Map<UUID, Boolean>) m.get("inconsistent");
        // h1 rated C,C (consistent), h2 rated I,C (inconsistent across its row).
        assertEquals(Boolean.FALSE, inc.get(h1));
        assertEquals(Boolean.TRUE, inc.get(h2));
    }
}
