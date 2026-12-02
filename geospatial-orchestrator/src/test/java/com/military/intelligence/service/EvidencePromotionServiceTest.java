package com.military.intelligence.service;

import com.military.intelligence.domain.Evidence;
import com.military.intelligence.repository.EvidencePromotionRepository;
import com.military.intelligence.repository.EvidenceRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;

class EvidencePromotionServiceTest {

    private Evidence ev(String tier, boolean synthetic) {
        Evidence e = new Evidence();
        e.setId(UUID.randomUUID());
        e.setSourceType("DOCUMENT");
        e.setIngestMethod("STRUCTURED");
        e.setStrength("THIRD_PARTY_REPORT");
        e.setSynthetic(synthetic);
        e.setProvenanceClass(tier);
        e.setSha256("hash");
        e.setTransformChain("[\"intake\"]");
        return e;
    }

    private EvidencePromotionService svc(Evidence e) {
        EvidenceRepository evRepo = Mockito.mock(EvidenceRepository.class);
        Mockito.when(evRepo.findById(e.getId())).thenReturn(Optional.of(e));
        Mockito.when(evRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        EvidencePromotionRepository promos = Mockito.mock(EvidencePromotionRepository.class);
        Mockito.when(promos.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));
        Mockito.when(promos.findById(any())).thenReturn(Optional.empty());
        return new EvidencePromotionService(evRepo, promos);
    }

    @Test
    void unverifiedPromotesWithJustification() {
        Evidence e = ev("UNVERIFIED", false);
        var p = svc(e).promote(e.getId(), "reviewer-1", "field report corroborated");
        assertEquals("REAL", e.getProvenanceClass());
        assertEquals(e.getId(), p.getEvidenceId());
    }

    @Test
    void shortJustificationRejected() {
        Evidence e = ev("UNVERIFIED", false);
        assertThrows(IllegalArgumentException.class,
                () -> svc(e).promote(e.getId(), "r", "short"));
    }

    @Test
    void syntheticNeverPromotable() {
        Evidence e = ev("SYNTHETIC", true);
        assertThrows(IllegalStateException.class,
                () -> svc(e).promote(e.getId(), "r", "long enough justification"));
    }

    @Test
    void missingHashBlocked() {
        Evidence e = ev("UNVERIFIED", false);
        e.setSha256(null);
        assertThrows(IllegalStateException.class,
                () -> svc(e).promote(e.getId(), "r", "long enough justification"));
    }
}
