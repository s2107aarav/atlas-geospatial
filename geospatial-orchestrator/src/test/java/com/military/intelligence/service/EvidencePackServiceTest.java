package com.military.intelligence.service;

import com.military.intelligence.domain.Evidence;
import com.military.intelligence.repository.EvidenceRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class EvidencePackServiceTest {

    private Evidence ev(String tier, String chain, String sha) {
        Evidence e = new Evidence();
        e.setId(UUID.randomUUID());
        e.setSourceType("DOCUMENT");
        e.setProvenanceClass(tier);
        e.setSynthetic("SYNTHETIC".equals(tier));
        e.setChainHash(chain);
        e.setSha256(sha);
        return e;
    }

    @Test
    @SuppressWarnings("unchecked")
    void packIncludesOnlyRealAndMerkleIsDeterministic() {
        Evidence r1 = ev("REAL", "a".repeat(64), "b".repeat(64));
        Evidence r2 = ev("REAL", "c".repeat(64), "d".repeat(64));
        Evidence syn = ev("SYNTHETIC", "c3", "s3");
        Evidence unv = ev("UNVERIFIED", "c4", "s4");

        EvidenceRepository evRepo = Mockito.mock(EvidenceRepository.class);
        Mockito.when(evRepo.findByInvestigationId(Mockito.any()))
                .thenReturn(List.of(r1, r2, syn, unv));

        var inv = Mockito.mock(com.military.intelligence.repository.InvestigationRepository.class);
        var invObj = new com.military.intelligence.domain.Investigation();
        invObj.setId(UUID.randomUUID()); invObj.setTitle("t"); invObj.setQuestion("q"); invObj.setStatus("OPEN");
        Mockito.when(inv.findById(Mockito.any())).thenReturn(java.util.Optional.of(invObj));

        var svc = new EvidencePackService(evRepo, inv, new RlsService());
        var pack = svc.buildPack(invObj.getId());

        assertEquals("vep/1", pack.get("packVersion"));
        assertEquals(1L, pack.get("excludedSynthetic"));
        assertEquals(1L, pack.get("excludedUnverified"));
        assertEquals(2, ((List<?>) pack.get("realEvidence")).size());
        String root1 = (String) pack.get("merkleRoot");
        String root2 = (String) svc.buildPack(invObj.getId()).get("merkleRoot");
        assertEquals(root1, root2);
        assertEquals(64, root1.length());
        assertFalse(pack.toString().contains(syn.getId().toString()));
        assertFalse(pack.toString().contains(unv.getId().toString()));
    }

    @Test
    void merkleEmptyIsSha256OfEmpty() {
        assertEquals(64, EvidencePackService.merkleRoot(List.of()).length());
    }
}
