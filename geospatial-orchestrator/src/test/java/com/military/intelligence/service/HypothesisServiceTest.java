package com.military.intelligence.service;

import com.military.intelligence.domain.Evidence;
import com.military.intelligence.domain.Hypothesis;
import com.military.intelligence.repository.EvidenceRepository;
import com.military.intelligence.repository.HypothesisRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;

class HypothesisServiceTest {

    private HypothesisRepository hypRepo;
    private HypothesisService service;
    private EntityManager em;

    private void setup() {
        hypRepo = Mockito.mock(HypothesisRepository.class);
        Mockito.when(hypRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        EvidenceRepository evRepo = Mockito.mock(EvidenceRepository.class);
        service = new HypothesisService(hypRepo, evRepo, new EvidenceQuarantineService(evRepo));
        em = Mockito.mock(EntityManager.class, Mockito.RETURNS_DEEP_STUBS);
        ReflectionTestUtils.setField(service, "entityManager", em);
    }

    private Evidence cleanEvidence(UUID id) {
        Evidence e = new Evidence();
        e.setId(id);
        e.setSourceType("SATELLITE_OPTICAL");
        e.setIngestMethod("UPLOAD");
        e.setStrength("DIRECT_OBSERVATION");
        e.setSynthetic(false);
        e.setProvenanceClass("REAL");
        e.setSha256("hash");
        e.setTransformChain("[\"upload\"]");
        return e;
    }

    private Evidence cleanEvidenceIn(UUID id, UUID iid) {
        Evidence e = cleanEvidence(id);
        e.setInvestigationId(iid);
        return e;
    }

    @Test
    void createDefaultsOpenAndValidates() {
        setup();
        var h = service.create(UUID.randomUUID(), "Clearing expanded", null, "analyst-1");
        assertEquals("OPEN", h.getStatus());
        assertThrows(IllegalArgumentException.class,
                () -> service.create(UUID.randomUUID(), "  ", null, "a"));
        assertThrows(IllegalArgumentException.class,
                () -> service.create(UUID.randomUUID(), "X", "PROVEN", "a"));
    }

    @Test
    void quarantinedEvidenceCannotLink() {
        setup();
        Hypothesis h = service.create(UUID.randomUUID(), "H", null, "a");
        Mockito.when(hypRepo.findById(h.getId())).thenReturn(Optional.of(h));
        EvidenceRepository evRepo = Mockito.mock(EvidenceRepository.class);
        Evidence syn = cleanEvidence(UUID.randomUUID());
        syn.setInvestigationId(h.getInvestigationId());
        syn.setSynthetic(true);
        syn.setProvenanceClass("SYNTHETIC");
        Mockito.when(evRepo.findById(syn.getId())).thenReturn(Optional.of(syn));
        var svc2 = new HypothesisService(hypRepo, evRepo, new EvidenceQuarantineService(evRepo));
        ReflectionTestUtils.setField(svc2, "entityManager", em);
        assertThrows(IllegalStateException.class,
                () -> svc2.linkEvidence(h.getId(), syn.getId(), "SUPPORTS", null, "a"));
        Mockito.verify(em, Mockito.never()).createNativeQuery(anyString());
    }

    @Test
    void contradictionNeverAutoConcludes() {
        setup();
        Hypothesis h = service.create(UUID.randomUUID(), "H", null, "a");
        Mockito.when(hypRepo.findById(h.getId())).thenReturn(Optional.of(h));
        EvidenceRepository evRepo = Mockito.mock(EvidenceRepository.class);
        UUID v1 = UUID.randomUUID(), v2 = UUID.randomUUID();
        Mockito.when(evRepo.findById(v1)).thenReturn(Optional.of(cleanEvidenceIn(v1, h.getInvestigationId())));
        Mockito.when(evRepo.findById(v2)).thenReturn(Optional.of(cleanEvidenceIn(v2, h.getInvestigationId())));
        var svc2 = new HypothesisService(hypRepo, evRepo, new EvidenceQuarantineService(evRepo));
        ReflectionTestUtils.setField(svc2, "entityManager", em);
        svc2.linkEvidence(h.getId(), v1, "SUPPORTS", null, "a");
        svc2.linkEvidence(h.getId(), v2, "CONTRADICTS", null, "a");
        // System surfaces both sides; status stays analyst-owned.
        assertEquals("OPEN", h.getStatus());
    }

    @Test
    void detailSurfacesSidesAndDiversity() {
        setup();
        UUID hid = UUID.randomUUID();
        Hypothesis h = new Hypothesis();
        h.setId(hid);
        h.setStatement("H");
        h.setStatus("OPEN");
        Mockito.when(hypRepo.findById(hid)).thenReturn(Optional.of(h));
        jakarta.persistence.Query q = Mockito.mock(jakarta.persistence.Query.class);
        Mockito.when(em.createNativeQuery(anyString())).thenReturn(q);
        Mockito.when(q.setParameter(anyString(), any())).thenReturn(q);
        Mockito.when(q.getResultList()).thenReturn(List.of(
                new Object[]{UUID.randomUUID(), "SATELLITE_OPTICAL", "ops-team", "DIRECT_OBSERVATION", null, "SUPPORTS", null, "STRONG"},
                new Object[]{UUID.randomUUID(), "DOCUMENT", "watchdog", "THIRD_PARTY_REPORT", null, "CONTRADICTS", "date mismatch", null}));
        var d = service.detail(hid);
        assertEquals(true, d.get("contradictionDetected"));
        assertEquals(2, d.get("independentPublishers"));
        assertEquals(1, ((List<?>) d.get("supports")).size());
        assertEquals(1, ((List<?>) d.get("contradicts")).size());
        assertEquals("STRONG", ((List<Map<String, Object>>) (List<?>) d.get("supports")).get(0).get("linkStrength"));
    }

    @Test
    void badStanceAndStatusRejected() {
        setup();
        Hypothesis h = service.create(UUID.randomUUID(), "H", null, "a");
        Mockito.when(hypRepo.findById(h.getId())).thenReturn(Optional.of(h));
        assertThrows(IllegalArgumentException.class,
                () -> service.linkEvidence(h.getId(), UUID.randomUUID(), "MAYBE", null, "a"));
        assertThrows(IllegalArgumentException.class,
                () -> service.setStatus(h.getId(), "PROVEN", "a"));
    }

    @Test
    void invalidLinkStrengthRejected() {
        setup();
        Hypothesis h = service.create(UUID.randomUUID(), "H", null, "a");
        Mockito.when(hypRepo.findById(h.getId())).thenReturn(Optional.of(h));
        assertThrows(IllegalArgumentException.class,
                () -> service.linkEvidence(h.getId(), UUID.randomUUID(), "SUPPORTS", null, "a", "EXTREME"));
    }
}
