package com.military.intelligence.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.military.intelligence.domain.*;
import com.military.intelligence.repository.*;
import com.military.intelligence.controller.PlanController;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;

class AuditRegressionTest {
    @Test
    void foreignPlannerActionsHaveNoSideEffects() {
        UUID owner = UUID.randomUUID(), foreign = UUID.randomUUID();
        var action = new PlannedAction();
        action.setId(UUID.randomUUID()); action.setInvestigationId(owner);
        action.setKind("GDELT_PULL"); action.setStatus("PROPOSED"); action.setParams("{}");
        var actions = Mockito.mock(PlannedActionRepository.class);
        Mockito.when(actions.findForUpdate(action.getId())).thenReturn(Optional.of(action));
        var journal = Mockito.mock(JournalService.class);
        var investigations = Mockito.mock(InvestigationRepository.class);
        Mockito.when(investigations.existsById(any())).thenReturn(true);
        var collector = Mockito.mock(com.military.intelligence.service.collector.GdeltCollector.class);
        var evidence = Mockito.mock(EvidenceRepository.class);
        var service = new PlanningService(actions, investigations, Mockito.mock(HypothesisRepository.class),
                Mockito.mock(HypothesisService.class), Mockito.mock(CollectionGapRepository.class),
                Mockito.mock(CdseStacService.class), Mockito.mock(StacSceneRepository.class), evidence,
                collector, Mockito.mock(com.military.intelligence.service.collector.OpenMeteoCollector.class),
                Mockito.mock(com.military.intelligence.service.collector.OverpassCollector.class),
                Mockito.mock(com.military.intelligence.service.collector.FirmsCollector.class), journal,
                Mockito.mock(TemporalContradictionService.class), new ObjectMapper(), new PlannedActionLifecycle(actions, journal));
        var controller = new PlanController(investigations, service);
        assertEquals(400, controller.decide(foreign, action.getId(), Map.of("approve", true, "analyst", "reviewer")).getStatusCode().value());
        assertEquals("PROPOSED", action.getStatus());
        action.setStatus("APPROVED");
        assertEquals(400, controller.execute(foreign, action.getId()).getStatusCode().value());
        assertEquals("APPROVED", action.getStatus());
        Mockito.verify(actions, Mockito.never()).save(any());
        Mockito.verifyNoInteractions(journal, collector, evidence);
    }

    @Test
    void llmHttpResponseParsesFencedCitationUuidsAndTrailingSlash() throws Exception {
        UUID evidenceId = UUID.randomUUID();
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var mapper = new ObjectMapper();
        server.createContext("/v1/chat/completions", exchange -> {
            String content = "```json\n[{\"tag\":\"SOURCE_FACT\",\"text\":\"Recorded source\",\"evidenceIds\":[\"" + evidenceId + "\"]}]\n```";
            byte[] response = mapper.writeValueAsBytes(Map.of("choices", List.of(Map.of("message", Map.of("content", content)))));
            exchange.sendResponseHeaders(200, response.length);
            try (var stream = exchange.getResponseBody()) { stream.write(response); }
        });
        server.start();
        try {
            var provider = new HttpLlmProvider(mapper, new StatementValidator());
            ReflectionTestUtils.setField(provider, "endpoint", "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/");
            assertEquals(List.of(evidenceId), provider.draftFromInvestigation(Map.of()).get(0).get("evidenceIds"));
            assertThrows(IllegalArgumentException.class, () -> provider.parseStatements("[{\"tag\":\"SOURCE_FACT\",\"text\":\"x\",\"evidenceIds\":[null]}]"));
            assertThrows(IllegalArgumentException.class, () -> provider.parseStatements("[{\"tag\":\"SOURCE_FACT\",\"text\":\"x\",\"evidenceIds\":\"bad\"}]"));
        } finally { server.stop(0); }
    }

    @Test
    void repeatedEvidenceDoesNotCorroborateAnEvent() {
        var events = Mockito.mock(TimelineEventRepository.class);
        var evidence = Mockito.mock(EvidenceRepository.class);
        var service = new EventService(events);
        ReflectionTestUtils.setField(service, "evidence", evidence);
        UUID iid = UUID.randomUUID(), id = UUID.randomUUID();
        var row = new Evidence(); row.setId(id); row.setInvestigationId(iid);
        Mockito.when(evidence.findById(id)).thenReturn(Optional.of(row));
        assertThrows(IllegalArgumentException.class, () -> service.create(iid, "Observed", null, "unknown", List.of(id, id), null));
        Mockito.verifyNoInteractions(events);
    }

    @Test
    void achRejectsForeignAndUnverifiedEvidence() {
        var hypotheses = Mockito.mock(HypothesisRepository.class);
        var evidence = Mockito.mock(EvidenceRepository.class);
        var cells = Mockito.mock(AchCellRepository.class);
        UUID iid = UUID.randomUUID(), hid = UUID.randomUUID(), eid = UUID.randomUUID();
        var h = new Hypothesis(); h.setId(hid); h.setInvestigationId(iid);
        var e = new Evidence(); e.setId(eid); e.setInvestigationId(UUID.randomUUID());
        Mockito.when(hypotheses.findById(hid)).thenReturn(Optional.of(h));
        Mockito.when(evidence.findById(eid)).thenReturn(Optional.of(e));
        var service = new AchService(cells, hypotheses, evidence);
        assertThrows(IllegalArgumentException.class, () -> service.rate(hid, eid, "C", null, "reviewer"));
        e.setInvestigationId(iid); e.setProvenanceClass("UNVERIFIED");
        assertThrows(IllegalStateException.class, () -> service.rate(hid, eid, "C", null, "reviewer"));
        Mockito.verifyNoInteractions(cells);
    }
}
