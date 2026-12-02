package com.military.intelligence.service;

import com.military.intelligence.domain.Evidence;
import com.military.intelligence.repository.EvidenceRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class EvidenceQuarantineServiceTest {

    private Evidence base() {
        Evidence e = new Evidence();
        e.setId(UUID.randomUUID());
        e.setSourceType("SATELLITE_OPTICAL");
        e.setIngestMethod("UPLOAD");
        e.setStrength("DIRECT_OBSERVATION");
        e.setSynthetic(false);
        e.setProvenanceClass("REAL");
        e.setSha256("abc123");
        e.setTransformChain("[\"upload:x.tif\"]");
        return e;
    }

    private EvidenceQuarantineService serviceWith(Evidence e) {
        EvidenceRepository repo = Mockito.mock(EvidenceRepository.class);
        Mockito.when(repo.findById(e.getId())).thenReturn(Optional.of(e));
        return new EvidenceQuarantineService(repo);
    }

    @Test
    void cleanEvidenceAllowed() {
        Evidence e = base();
        assertTrue(serviceWith(e).canAttachToAssessment(e.getId()).allowed());
    }

    @Test
    void syntheticRejected() {
        Evidence e = base();
        e.setSynthetic(true);
        e.setProvenanceClass("SYNTHETIC");
        var v = serviceWith(e).canAttachToAssessment(e.getId());
        assertFalse(v.allowed());
        assertTrue(v.reason().contains("synthetic"));
    }

    @Test
    void unverifiedRejectedUntilPromotion() {
        Evidence e = base();
        e.setProvenanceClass("UNVERIFIED");
        var v = serviceWith(e).canAttachToAssessment(e.getId());
        assertFalse(v.allowed());
        assertTrue(v.reason().contains("unverified"));
    }

    @Test
    void missingHashRejected() {
        Evidence e = base();
        e.setSha256(null);
        assertFalse(serviceWith(e).canAttachToAssessment(e.getId()).allowed());
    }

    @Test
    void missingTransformRejected() {
        Evidence e = base();
        e.setTransformChain(" ");
        assertFalse(serviceWith(e).canAttachToAssessment(e.getId()).allowed());
    }

    @Test
    void unknownIdRejected() {
        EvidenceRepository repo = Mockito.mock(EvidenceRepository.class);
        Mockito.when(repo.findById(Mockito.any())).thenReturn(Optional.empty());
        assertFalse(new EvidenceQuarantineService(repo)
                .canAttachToAssessment(UUID.randomUUID()).allowed());
    }
}
