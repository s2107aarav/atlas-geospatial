package com.military.intelligence.service;

import com.military.intelligence.domain.Evidence;
import com.military.intelligence.domain.GroundingAudit;
import com.military.intelligence.domain.StatementTag;
import com.military.intelligence.repository.EvidenceRepository;
import com.military.intelligence.repository.GroundingAuditRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;

class GroundingServiceTest {

    private Evidence ev(UUID iid) {
        Evidence e = new Evidence();
        e.setId(UUID.randomUUID());
        e.setInvestigationId(iid);
        e.setProvenanceClass("UNVERIFIED");
        return e;
    }

    private GroundingService service(EvidenceRepository evRepo, List<GroundingAudit> saved) {
        GroundingAuditRepository audits = Mockito.mock(GroundingAuditRepository.class);
        Mockito.when(audits.saveAndFlush(any())).thenAnswer(i -> {
            saved.add(i.getArgument(0));
            return i.getArgument(0);
        });
        Mockito.when(audits.findByInvestigationId(any())).thenAnswer(i ->
                saved.stream().filter(r -> i.getArgument(0).equals(r.getInvestigationId())).toList());
        return new GroundingService(new StatementValidator(evRepo), audits, new GroundingAuditWriter(audits));
    }

    private EvidenceRepository repoWith(Evidence... rows) {
        EvidenceRepository evRepo = Mockito.mock(EvidenceRepository.class);
        Mockito.when(evRepo.findAllById(any())).thenAnswer(i -> {
            java.util.Collection<UUID> ids = (java.util.Collection<UUID>) i.getArgument(0);
            List<Evidence> out = new ArrayList<>();
            for (Evidence e : rows) {
                if (ids.contains(e.getId())) out.add(e);
            }
            return out;
        });
        return evRepo;
    }

    @Test
    void fabricatedCitationRejectedAndAudited() {
        UUID iid = UUID.randomUUID();
        Evidence real = ev(iid);
        List<GroundingAudit> saved = new ArrayList<>();
        var svc = service(repoWith(real), saved);
        UUID fake = UUID.randomUUID();
        var batch = List.of(new StatementValidator.CheckedStatement(
                StatementTag.SOURCE_FACT, "phantom claim", List.of(real.getId(), fake), null));
        var ex = assertThrows(IllegalStateException.class, () -> svc.check(iid, "LLM", batch));
        assertTrue(ex.getMessage().contains("does not exist"));
        assertEquals(1, saved.size());
        assertEquals(1, saved.get(0).getInvalid());
        assertEquals(1, saved.get(0).getStatements());
    }

    @Test
    void foreignCaseCitationRejected() {
        UUID iid = UUID.randomUUID();
        Evidence foreign = ev(UUID.randomUUID());
        List<GroundingAudit> saved = new ArrayList<>();
        var svc = service(repoWith(foreign), saved);
        var batch = List.of(new StatementValidator.CheckedStatement(
                StatementTag.SOURCE_FACT, "borrowed claim", List.of(foreign.getId()), null));
        assertThrows(IllegalStateException.class, () -> svc.check(iid, "DRAFT", batch));
        assertEquals(1, saved.get(0).getInvalid());
    }

    @Test
    void tiersReportedAndMetricsComputed() {
        UUID iid = UUID.randomUUID();
        Evidence a = ev(iid);
        a.setProvenanceClass("REAL");
        Evidence b = ev(iid);
        List<GroundingAudit> saved = new ArrayList<>();
        var svc = service(repoWith(a, b), saved);
        var batch = List.of(
                new StatementValidator.CheckedStatement(
                        StatementTag.SOURCE_FACT, "grounded", List.of(a.getId()), null),
                new StatementValidator.CheckedStatement(
                        StatementTag.INSUFFICIENT_EVIDENCE, "thin here", List.of(), null));
        var out = svc.check(iid, "DRAFT", batch);
        assertEquals(2, out.accepted().size());
        assertEquals("REAL", out.tiers().get(0).get(a.getId()));
        var m = svc.metrics(iid);
        assertEquals(1, m.get("batches"));
        assertEquals(2, m.get("statements"));
        assertEquals(1, m.get("cited"));
        assertEquals(1, m.get("refused"));
        assertEquals(0, m.get("invalid"));
        assertEquals(0.5, m.get("attributionRate"));
        assertEquals(0.5, m.get("refusalRate"));
        assertEquals(0.0, m.get("unsupportedRate"));
        assertEquals(1.0, m.get("citationValidity"));
    }

    @Test
    void emptyMetricsAreNullNotZero() {
        List<GroundingAudit> saved = new ArrayList<>();
        var svc = service(repoWith(), saved);
        var m = svc.metrics(UUID.randomUUID());
        assertNull(m.get("attributionRate"));
        assertEquals(0, m.get("batches"));
    }

    @Test
    void unknownSourceRejected() {
        List<GroundingAudit> saved = new ArrayList<>();
        var svc = service(repoWith(), saved);
        assertThrows(IllegalArgumentException.class,
                () -> svc.check(UUID.randomUUID(), "BLOG", List.of()));
        assertTrue(saved.isEmpty());
    }

    @Test
    void generativeGating() {
        List<GroundingAudit> saved = new ArrayList<>();
        var svc = service(repoWith(), saved);
        LlmProvider off = Mockito.mock(LlmProvider.class);
        Mockito.when(off.isConfigured()).thenReturn(false);
        assertThrows(IllegalStateException.class,
                () -> svc.groundedDraft(UUID.randomUUID(), off, Map.of()));
        assertTrue(saved.isEmpty());

        UUID iid = UUID.randomUUID();
        Evidence a = ev(iid);
        var svc2 = service(repoWith(a), new ArrayList<>());
        LlmProvider on = Mockito.mock(LlmProvider.class);
        Mockito.when(on.isConfigured()).thenReturn(true);
        Mockito.when(on.draftFromInvestigation(any())).thenReturn(List.of(Map.of(
                "tag", "SOURCE_FACT", "text", "x",
                "evidenceIds", List.of(a.getId().toString()))));
        var out = svc2.groundedDraft(iid, on, Map.of("investigationId", iid.toString()));
        assertEquals(1, out.accepted().size());

        // malformed UUID from the model dies closed
        Mockito.when(on.draftFromInvestigation(any())).thenReturn(List.of(Map.of(
                "tag", "SOURCE_FACT", "text", "x", "evidenceIds", List.of("not-a-uuid"))));
        assertThrows(IllegalStateException.class,
                () -> svc2.groundedDraft(iid, on, Map.of()));
    }
}
