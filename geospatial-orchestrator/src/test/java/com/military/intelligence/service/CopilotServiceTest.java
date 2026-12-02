package com.military.intelligence.service;

import com.military.intelligence.domain.Evidence;
import com.military.intelligence.domain.Hypothesis;
import com.military.intelligence.repository.CopilotOutputRepository;
import com.military.intelligence.repository.EvidenceRepository;
import com.military.intelligence.repository.GroundingAuditRepository;
import com.military.intelligence.repository.HypothesisRepository;
import com.military.intelligence.repository.InvestigationRepository;
import com.military.intelligence.repository.TimelineEventRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;

class CopilotServiceTest {

    private CopilotService service;
    private HypothesisService hypSvc;
    private HypothesisRepository hypRepo;

    private UUID evId;
    private UUID hypId;
    private UUID iid;

    private void setup() {
        InvestigationRepository inv = Mockito.mock(InvestigationRepository.class);
        Mockito.when(inv.existsById(any())).thenReturn(true);
        EvidenceRepository evRepo = Mockito.mock(EvidenceRepository.class);
        evId = UUID.randomUUID();
        iid = UUID.randomUUID();
        Evidence e = new Evidence();
        e.setId(evId);
        e.setInvestigationId(iid);
        e.setSourceType("DOCUMENT");
        e.setStrength("THIRD_PARTY_REPORT");
        e.setSynthetic(false);
        e.setProvenanceClass("UNVERIFIED");
        Mockito.when(evRepo.findByInvestigationId(any())).thenReturn(List.of(e));
        Mockito.when(evRepo.findAllById(any())).thenAnswer(i -> {
            java.util.Collection<UUID> ids = (java.util.Collection<UUID>) i.getArgument(0);
            return ids.contains(evId) ? List.of(e) : List.of();
        });
        hypRepo = Mockito.mock(HypothesisRepository.class);
        hypId = UUID.randomUUID();
        Hypothesis h = new Hypothesis();
        h.setId(hypId);
        h.setStatement("Clearing expanded");
        h.setStatus("OPEN");
        Mockito.when(hypRepo.findByInvestigationId(any())).thenReturn(List.of(h));
        h.setInvestigationId(iid);
        Mockito.when(hypRepo.findById(hypId)).thenReturn(java.util.Optional.of(h));
        EvidenceQuarantineService quarantine = new EvidenceQuarantineService(evRepo);
        hypSvc = Mockito.mock(HypothesisService.class);
        Mockito.when(hypSvc.detail(hypId)).thenReturn(Map.of(
                "id", hypId, "statement", "Clearing expanded", "status", "OPEN",
                "supports", List.of(Map.of("evidenceId", evId)),
                "contradicts", List.of(),
                "neutral", List.of()));
        GapService gaps = Mockito.mock(GapService.class);
        Mockito.when(gaps.suggest(any())).thenReturn(List.of());
        TimelineEventRepository events = Mockito.mock(TimelineEventRepository.class);
        Mockito.when(events.findByInvestigationIdOrderByObservedAtAsc(any())).thenReturn(List.of());
        CopilotOutputRepository outs = Mockito.mock(CopilotOutputRepository.class);
        Mockito.when(outs.save(any())).thenAnswer(i -> i.getArgument(0));
        GroundingService grounding = new GroundingService(
                new StatementValidator(evRepo),
                Mockito.mock(GroundingAuditRepository.class),
                new GroundingAuditWriter(Mockito.mock(GroundingAuditRepository.class)));
        service = new CopilotService(inv, evRepo, hypRepo, hypSvc, gaps, events, outs,
                new StatementValidator(), grounding);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "rls", new RlsService());
    }

    @Test
    void summaryCountsStoredRowsOnly() {
        setup();
        var out = service.summarize(UUID.randomUUID());
        assertEquals(1, out.get("evidenceCount"));
        assertTrue(out.get("text").toString().contains("1 evidence rows"));
    }

    @Test
    void draftCitesOnlyStoredEvidence() {
        setup();
        var out = service.draft(iid, List.of(hypId));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sentences = (List<Map<String, Object>>) out.get("sentences");
        assertEquals(1, sentences.size());
        assertEquals("SOURCE_FACT", sentences.get(0).get("tag"));
        assertTrue(sentences.get(0).get("evidenceIds").toString().contains(evId.toString()));
    }

    @Test
    void emptyHypothesisYieldsInsufficient() {
        setup();
        UUID bare = UUID.randomUUID();
        var hypothesis = new Hypothesis();
        hypothesis.setId(bare);
        hypothesis.setInvestigationId(iid);
        Mockito.when(hypRepo.findById(bare)).thenReturn(java.util.Optional.of(hypothesis));
        Mockito.when(hypSvc.detail(bare)).thenReturn(Map.of(
                "id", bare, "statement", "Untested claim", "status", "OPEN",
                "supports", List.of(), "contradicts", List.of(), "neutral", List.of()));
        var out = service.draft(iid, List.of(bare));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sentences = (List<Map<String, Object>>) out.get("sentences");
        assertEquals("INSUFFICIENT_EVIDENCE", sentences.get(0).get("tag"));
    }

    @Test
    void unknownInvestigationRejected() {
        InvestigationRepository inv = Mockito.mock(InvestigationRepository.class);
        Mockito.when(inv.existsById(any())).thenReturn(false);
        var s = new CopilotService(inv, Mockito.mock(EvidenceRepository.class),
                Mockito.mock(HypothesisRepository.class), Mockito.mock(HypothesisService.class),
                Mockito.mock(GapService.class), Mockito.mock(TimelineEventRepository.class),
                Mockito.mock(CopilotOutputRepository.class), new StatementValidator(),
                Mockito.mock(GroundingService.class));
        assertThrows(IllegalArgumentException.class, () -> s.summarize(UUID.randomUUID()));
    }

    @Test
    void noGenerativeModelByDefault() {
        var llm = new NoOpLlmProvider(new HttpLlmProvider(
                new com.fasterxml.jackson.databind.ObjectMapper(), new StatementValidator()));
        assertFalse(llm.isConfigured());
        assertThrows(IllegalStateException.class, () -> llm.draftFromInvestigation(Map.of()));
    }
}
