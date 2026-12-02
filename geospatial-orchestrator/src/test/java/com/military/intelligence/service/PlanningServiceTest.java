package com.military.intelligence.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.military.intelligence.domain.CollectionGap;
import com.military.intelligence.domain.Evidence;
import com.military.intelligence.domain.Hypothesis;
import com.military.intelligence.domain.PlannedAction;
import com.military.intelligence.repository.CollectionGapRepository;
import com.military.intelligence.repository.EvidenceRepository;
import com.military.intelligence.repository.HypothesisRepository;
import com.military.intelligence.repository.InvestigationRepository;
import com.military.intelligence.repository.PlannedActionRepository;
import com.military.intelligence.repository.StacSceneRepository;
import com.military.intelligence.service.collector.GdeltCollector;
import com.military.intelligence.service.collector.OpenMeteoCollector;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;

class PlanningServiceTest {

    private PlanningService svc(PlannedActionRepository actions, GdeltCollector gdelt) {
        InvestigationRepository inv = Mockito.mock(InvestigationRepository.class);
        Mockito.when(inv.existsById(any())).thenReturn(true);
        return new PlanningService(
                actions, inv,
                Mockito.mock(HypothesisRepository.class),
                Mockito.mock(HypothesisService.class),
                Mockito.mock(CollectionGapRepository.class),
                Mockito.mock(CdseStacService.class),
                Mockito.mock(StacSceneRepository.class),
                Mockito.mock(EvidenceRepository.class),
                gdelt == null ? Mockito.mock(GdeltCollector.class) : gdelt,
                Mockito.mock(OpenMeteoCollector.class),
                Mockito.mock(com.military.intelligence.service.collector.OverpassCollector.class),
                Mockito.mock(com.military.intelligence.service.collector.FirmsCollector.class),
                Mockito.mock(JournalService.class),
                Mockito.mock(TemporalContradictionService.class),
                new ObjectMapper(), new PlannedActionLifecycle(actions, Mockito.mock(JournalService.class)));
    }

    private PlannedActionRepository repoReturning(PlannedAction p) {
        PlannedActionRepository actions = Mockito.mock(PlannedActionRepository.class);
        Mockito.when(actions.save(any())).thenAnswer(i -> i.getArgument(0));
        Mockito.when(actions.findForUpdate(p.getId())).thenReturn(Optional.of(p));
        return actions;
    }

    private static Hypothesis hyp(String stmt) {
        Hypothesis h = new Hypothesis();
        h.setId(UUID.randomUUID());
        h.setStatement(stmt);
        h.setStatus("OPEN");
        return h;
    }

    @Test
    void keywordsSkipStopwords() {
        assertEquals(List.of("quarry", "clearing", "expand", "wetland", "buffer"),
                PlanningService.keywords("Did the quarry clearing expand into the wetland buffer?"));
        assertTrue(PlanningService.keywords(null).isEmpty());
    }

    @Test
    void validatedParamsReject() {
        var svc = svc(Mockito.mock(PlannedActionRepository.class), null);
        assertThrows(IllegalArgumentException.class,
                () -> svc.validatedParams("NOPE", Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> svc.validatedParams("STAC_SEARCH", Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> svc.validatedParams("GDELT_PULL", Map.of("query", "  ", "timespan", "7d")));
        assertThrows(IllegalArgumentException.class,
                () -> svc.validatedParams("GDELT_PULL", Map.of("query", "quarry", "timespan", "week")));
        assertThrows(IllegalArgumentException.class,
                () -> svc.validatedParams("WEATHER_PULL", Map.of("lat", 999, "lon", 0)));
        var ok = svc.validatedParams("GDELT_PULL", Map.of("query", "quarry", "timespan", "7d"));
        assertEquals("quarry", ok.get("query"));
        assertThrows(IllegalArgumentException.class,
                () -> svc.validatedParams("OVERPASS_QUERY", Map.of("bbox", "0,0,10,10")));
        assertThrows(IllegalArgumentException.class,
                () -> svc.validatedParams("OVERPASS_QUERY",
                        Map.of("bbox", "13.0,52.3,13.8,52.7", "tags", List.of("shop"))));
        var ov = svc.validatedParams("OVERPASS_QUERY",
                Map.of("bbox", "13.0,52.3,13.8,52.7", "tags", List.of("military", "aeroway")));
        assertEquals(List.of("military", "aeroway"), ov.get("tags"));
        assertThrows(IllegalArgumentException.class,
                () -> svc.validatedParams("FIRMS_PULL", Map.of("area", "world", "dayRange", 9)));
        var fw = svc.validatedParams("FIRMS_PULL", Map.of("area", "world", "dayRange", 2));
        assertEquals("VIIRS_SNPP_NRT", fw.get("source"));
    }

    @Test
    void decideRequiresCompleteParamsAndSingleTransition() {
        PlannedAction p = new PlannedAction();
        p.setId(UUID.randomUUID());
        p.setInvestigationId(UUID.randomUUID());
        p.setKind("STAC_SEARCH");
        p.setParams("{}");
        p.setRationale("gap imagery");
        p.setExpectedGain(0.6f);
        p.setStatus("PROPOSED");
        var svc = svc(repoReturning(p), null);

        // incomplete: approval refused with reasons, status untouched
        assertThrows(IllegalArgumentException.class,
                () -> svc.decide(p.getInvestigationId(), p.getId(), true, "analyst-1", null));
        assertEquals("PROPOSED", p.getStatus());

        // analyst completes params at approval
        var done = svc.decide(p.getInvestigationId(), p.getId(), true, "analyst-1", Map.of(
                "bbox", "13.0,52.3,13.8,52.7",
                "datetimeFrom", "2024-06-01T00:00:00Z",
                "datetimeTo", "2024-06-10T00:00:00Z",
                "limit", 5));
        assertEquals("APPROVED", done.getStatus());
        assertEquals("analyst-1", done.getDecidedBy());

        // second decision refused
        assertThrows(IllegalArgumentException.class,
                () -> svc.decide(p.getInvestigationId(), p.getId(), false, "analyst-1", null));

        // analyst required
        PlannedAction q = new PlannedAction();
        q.setId(UUID.randomUUID());
        q.setInvestigationId(UUID.randomUUID());
        q.setKind("ANALYST_TASK");
        q.setParams("{}");
        q.setRationale("human work");
        q.setExpectedGain(0.3f);
        q.setStatus("PROPOSED");
        var svc2 = svc(repoReturning(q), null);
        assertThrows(IllegalArgumentException.class,
                () -> svc2.decide(q.getInvestigationId(), q.getId(), false, "  ", null));
    }

    @Test
    void executeOnlyApprovedAndBound() {
        PlannedAction p = new PlannedAction();
        p.setId(UUID.randomUUID());
        p.setInvestigationId(UUID.randomUUID());
        p.setKind("GDELT_PULL");
        p.setParams("{\"query\":\"quarry\",\"timespan\":\"7d\"}");
        p.setRationale("discriminate");
        p.setExpectedGain(0.65f);
        p.setStatus("PROPOSED");

        GdeltCollector gdelt = Mockito.mock(GdeltCollector.class);
        Evidence e = new Evidence();
        e.setId(UUID.randomUUID());
        Mockito.when(gdelt.collectMany(any(), any(), any())).thenReturn(List.of(e));
        var svc = svc(repoReturning(p), gdelt);

        assertThrows(IllegalArgumentException.class, () -> svc.execute(p.getInvestigationId(), p.getId()));

        p.setStatus("APPROVED");
        p.setDecidedBy("analyst-1");
        var done = svc.execute(p.getInvestigationId(), p.getId());
        assertEquals("EXECUTED", done.getStatus());
        assertEquals(List.of(e.getId()), List.of(done.getResultEvidenceIds()));
    }

    @Test
    void reservedKindFailsExplicitly() {
        PlannedAction p = new PlannedAction();
        p.setId(UUID.randomUUID());
        p.setInvestigationId(UUID.randomUUID());
        p.setKind("ADSB_QUERY");
        p.setParams("{}");
        p.setRationale("movement track");
        p.setExpectedGain(0.5f);
        p.setStatus("APPROVED");
        p.setDecidedBy("analyst-1");
        var svc = svc(repoReturning(p), null);
        var done = svc.execute(p.getInvestigationId(), p.getId());
        assertEquals("FAILED", done.getStatus());
        assertTrue(done.getError().contains("unbound"));
    }

    @Test
    void executeOverpassPersistsRows() {
        PlannedAction p = new PlannedAction();
        p.setId(UUID.randomUUID());
        UUID iid = UUID.randomUUID();
        p.setInvestigationId(iid);
        p.setKind("OVERPASS_QUERY");
        p.setParams("{\"bbox\":\"13.0,52.3,13.8,52.7\",\"tags\":[\"military\"]}");
        p.setRationale("facility lookup");
        p.setExpectedGain(0.6f);
        p.setStatus("APPROVED");
        p.setDecidedBy("analyst-1");
        PlannedActionRepository actions = repoReturning(p);
        var overpass = Mockito.mock(com.military.intelligence.service.collector.OverpassCollector.class);
        Evidence e = new Evidence();
        e.setId(UUID.randomUUID());
        Mockito.when(overpass.collectMany(any(), any(), any())).thenReturn(List.of(e));
        InvestigationRepository inv = Mockito.mock(InvestigationRepository.class);
        Mockito.when(inv.existsById(any())).thenReturn(true);
        var svc = new PlanningService(actions, inv,
                Mockito.mock(HypothesisRepository.class), Mockito.mock(HypothesisService.class),
                Mockito.mock(CollectionGapRepository.class), Mockito.mock(CdseStacService.class),
                Mockito.mock(StacSceneRepository.class), Mockito.mock(EvidenceRepository.class),
                Mockito.mock(GdeltCollector.class), Mockito.mock(OpenMeteoCollector.class),
                overpass, Mockito.mock(com.military.intelligence.service.collector.FirmsCollector.class),
                Mockito.mock(JournalService.class), Mockito.mock(TemporalContradictionService.class),
                new ObjectMapper(), new PlannedActionLifecycle(actions, Mockito.mock(JournalService.class)));
        var done = svc.execute(p.getInvestigationId(), p.getId());
        assertEquals("EXECUTED", done.getStatus());
        assertEquals(List.of(e.getId()), List.of(done.getResultEvidenceIds()));
    }

    @Test
    void proposeHPairAndGaps() {
        UUID iid = UUID.randomUUID();
        HypothesisRepository hypRepo = Mockito.mock(HypothesisRepository.class);
        Hypothesis h1 = hyp("Quarry clearing expanded into the wetland buffer");
        Hypothesis h2 = hyp("Quarry work stayed inside the approved eastern zone");
        Mockito.when(hypRepo.findByInvestigationId(iid)).thenReturn(List.of(h1, h2));
        CollectionGapRepository gapRepo = Mockito.mock(CollectionGapRepository.class);
        CollectionGap g = new CollectionGap();
        g.setId(UUID.randomUUID());
        g.setDescription("No imagery April-July");
        g.setNeededType("SATELLITE_OPTICAL");
        g.setStatus("OPEN");
        g.setCreatedAt(new Timestamp(System.currentTimeMillis()));
        Mockito.when(gapRepo.findByInvestigationId(iid)).thenReturn(List.of(g));
        PlannedActionRepository actions = Mockito.mock(PlannedActionRepository.class);
        Mockito.when(actions.save(any())).thenAnswer(i -> i.getArgument(0));
        InvestigationRepository inv = Mockito.mock(InvestigationRepository.class);
        Mockito.when(inv.existsById(iid)).thenReturn(true);
        var svc = new PlanningService(actions, inv, hypRepo,
                Mockito.mock(HypothesisService.class), gapRepo,
                Mockito.mock(CdseStacService.class), Mockito.mock(StacSceneRepository.class),
                Mockito.mock(EvidenceRepository.class), Mockito.mock(GdeltCollector.class),
                Mockito.mock(OpenMeteoCollector.class),
                Mockito.mock(com.military.intelligence.service.collector.OverpassCollector.class),
                Mockito.mock(com.military.intelligence.service.collector.FirmsCollector.class),
                Mockito.mock(JournalService.class),
                Mockito.mock(TemporalContradictionService.class), new ObjectMapper(), new PlannedActionLifecycle(actions, Mockito.mock(JournalService.class)));
        var out = svc.propose(iid, h1.getId(), h2.getId());
        assertEquals(2, out.size());
        assertEquals("GDELT_PULL", out.get(0).getKind());
        assertEquals("STAC_SEARCH", out.get(1).getKind());
        assertTrue(out.stream().allMatch(a -> "PROPOSED".equals(a.getStatus())));
    }
}
