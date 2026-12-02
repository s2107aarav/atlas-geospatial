package com.military.intelligence.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.military.intelligence.domain.*;
import com.military.intelligence.repository.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** Runs against a disposable database initialized with every numbered migration. */
@SpringBootTest(properties = {"spring.rabbitmq.listener.simple.auto-startup=false", "spring.rabbitmq.dynamic=false",
        "APP_API_KEY=integration-test-key", "spring.jpa.open-in-view=false"})
@EnabledIfEnvironmentVariable(named = "ATLAS_TEST_DB_URL", matches = ".+")
class PostgresIntegrityTest {
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> System.getenv("ATLAS_TEST_DB_URL"));
        properties.add("spring.datasource.username", () -> System.getenv().getOrDefault("ATLAS_TEST_DB_USER", "postgres"));
        properties.add("spring.datasource.password", () -> System.getenv().getOrDefault("ATLAS_TEST_DB_PASSWORD", ""));
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired RlsService rls;
    @Autowired EvidenceRepository evidence;
    @Autowired SignoffService signoff;
    @Autowired RubricService rubric;
    @Autowired MetricsService metrics;
    @Autowired CopilotService copilot;
    @Autowired ReplayService replay;
    @Autowired JournalService journal;
    @Autowired PlanningService planning;
    @Autowired GroundingService grounding;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;
    @Autowired TacticalTerrainRepository terrain;
    @Autowired com.military.intelligence.controller.EvidenceController evidenceController;

    UUID investigation() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO investigation(id,title,question) VALUES (?, 'Integration case', 'What does the evidence support?')", id);
        return id;
    }

    UUID insertEvidence(UUID iid, boolean synthetic) {
        UUID id = UUID.randomUUID();
        rls.asTraining(() -> jdbc.update("INSERT INTO evidence(id,investigation_id,source_type,ingest_method,synthetic,provenance_class,sha256,transform_chain) VALUES (?,?,'DOCUMENT','TEST',?,?,?,CAST(? AS jsonb))",
                id, iid, synthetic, synthetic ? "SYNTHETIC" : "REAL", "a".repeat(64), "[\"test\"]"));
        return id;
    }

    @Test
    @SuppressWarnings("unchecked")
    void realRoleCannotBlindTaintGates() {
        UUID iid = investigation(), eid = insertEvidence(iid, true), hid = UUID.randomUUID();
        jdbc.update("INSERT INTO hypothesis(id,investigation_id,statement,origin) VALUES (?,?,'Training claim','AUTO_RED_TEAM')", hid, iid);
        rls.asTraining(() -> jdbc.update("INSERT INTO hypothesis_evidence(hypothesis_id,evidence_id,stance) VALUES (?,?,'SUPPORTS')", hid, eid));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM evidence WHERE investigation_id = ?", Integer.class, iid));
        assertEquals(1L, metrics.investigationMetrics(iid).get("evidenceSynthetic"));
        assertTrue(copilot.summarize(iid).get("text").toString().contains("1 synthetic"));
        var criteria = (List<Map<String, Object>>) rubric.evaluate(iid).get("criteria");
        assertTrue(criteria.stream().anyMatch(c -> c.get("id").equals("no_synthetic_taint") && Boolean.FALSE.equals(c.get("met"))));
        var checks = (List<Map<String, Object>>) signoff.checklist(iid).get("checks");
        assertTrue(checks.stream().anyMatch(c -> c.get("id").equals("synthetic-taint-disclosed") && Boolean.FALSE.equals(c.get("pass"))));
        assertEquals("app_real", jdbc.queryForObject("SELECT current_user", String.class));
    }

    @Test
    void replayExportsOnlyVisibleReferencesAndVerifiesItsOwnBundle() {
        UUID iid = investigation(), hidden = insertEvidence(iid, true), visible = insertEvidence(iid, false);
        UUID entity = UUID.randomUUID(), event = UUID.randomUUID(), hyp = UUID.randomUUID();
        jdbc.update("INSERT INTO entity(id,investigation_id,kind,canonical_name) VALUES (?,?,'LOCATION','Test site')", entity, iid);
        jdbc.update("INSERT INTO event(id,investigation_id,title) VALUES (?,?,'Test event')", event, iid);
        jdbc.update("INSERT INTO hypothesis(id,investigation_id,statement) VALUES (?,?,'Test hypothesis')", hyp, iid);
        for (UUID eid : List.of(hidden, visible)) {
            jdbc.update("INSERT INTO entity_evidence(entity_id,evidence_id) VALUES (?,?)", entity, eid);
            jdbc.update("INSERT INTO event_evidence(event_id,evidence_id) VALUES (?,?)", event, eid);
            jdbc.update("INSERT INTO ach_cell(hypothesis_id,evidence_id) VALUES (?,?)", hyp, eid);
        }
        var bundle = replay.exportBundle(iid);
        var verified = replay.verifyBundle(bundle);
        assertEquals(true, verified.get("valid"), verified.toString());
        assertFalse(bundle.get("tables").toString().contains(hidden.toString()));
    }

    @Test
    void chainVerificationSeesSyntheticAndRealRows() {
        UUID iid = investigation();
        insertEvidence(iid, false); insertEvidence(iid, true); insertEvidence(iid, false);
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM evidence_chain_failures()", Integer.class));
        assertEquals(0, rls.asTraining(() -> jdbc.queryForObject("SELECT count(*) FROM evidence_chain_failures()", Integer.class)));
    }

    @Test
    void concurrentJournalAppendsRemainOrderedAndReplayable() throws Exception {
        UUID iid = investigation();
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Future<?>> tasks = new ArrayList<>();
            for (int i = 0; i < 18; i++) tasks.add(pool.submit(() -> journal.appendQuiet(iid, "reviewer", "REVIEW", null)));
            for (var task : tasks) task.get(20, TimeUnit.SECONDS);
        } finally { pool.shutdownNow(); }
        assertEquals(18, journal.list(iid).size());
        assertEquals(true, journal.verify(iid).get("valid"));
        var verification = replay.verifyBundle(replay.exportBundle(iid));
        assertEquals(true, verification.get("valid"), verification.toString());
    }

    @Test
    void rejectedDraftAuditSurvivesCallerRollback() {
        UUID iid = investigation();
        var transaction = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        assertThrows(IllegalStateException.class, () -> transaction.execute(status -> grounding.check(iid, "DRAFT",
                List.of(new StatementValidator.CheckedStatement(StatementTag.SOURCE_FACT, "Unsupported", List.of(UUID.randomUUID()), null)))));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM grounding_audit WHERE investigation_id = ? AND invalid = 1", Integer.class, iid));
    }

    @Test
    void foreignPlannerActionIsUntouchedInPostgres() {
        UUID owner = investigation(), other = investigation(), action = UUID.randomUUID();
        jdbc.update("INSERT INTO planned_action(id,investigation_id,kind,params,rationale,status) VALUES (?,?,'GDELT_PULL','{}','Test','APPROVED')", action, owner);
        assertThrows(IllegalArgumentException.class, () -> planning.execute(other, action));
        assertThrows(IllegalArgumentException.class, () -> planning.decide(other, action, false, "reviewer", null));
        assertEquals("APPROVED", jdbc.queryForObject("SELECT status FROM planned_action WHERE id = ?", String.class, action));
        assertTrue(journal.list(owner).isEmpty());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM evidence WHERE investigation_id = ?", Integer.class, owner));
    }

    @Test
    void retrievalListenerCommitsQuarantinedLedgerUnderRls() throws Exception {
        var repository = mock(TacticalTerrainRepository.class);
        Object[] row = {"Forest/1.png", 48.0, 8.0, .9, "Forest", .5, .1, 500.0, .8, .8, .8, .85};
        when(repository.findNearestNeighborsNative(anyString(), anyInt(), anyDouble(), any(), anyString(),
                anyDouble(), anyDouble(), anyDouble(), anyDouble(), anyDouble(), anyDouble(), anyDouble(),
                any(), any(), any(), any(), anyString(), anyString(), anyString(), anyInt(), anyString(), any()))
                .thenReturn(Collections.singletonList(row));
        var states = mock(StateManager.class);
        UUID task = UUID.randomUUID();
        when(states.getState(task)).thenReturn(new StatePayload(TaskStatus.PROCESSING, null, null, null, Map.of()));
        var listener = new VectorResponseListener(repository, mock(SseRegistry.class), states, mock(TaskMetricRepository.class), new ObjectMapper(), evidence);
        ReflectionTestUtils.setField(listener, "rls", rls);
        var payload = new VectorResponsePayload();
        payload.setTaskId(task); payload.setVector(Collections.nCopies(768, 0.5f));
        payload.setModelId("ibm-nasa-geospatial/Prithvi-EO-1.0-100M");
        payload.setModelVersion("1.1.0-s2-hls6-physical");
        payload.setModelRevision("f3a9ea7a1723621b0aeceb4de993093704d712c5");
        payload.setBandConfiguration("B02,B03,B04,B8A,B11,B12");
        payload.setEmbeddingDim(768); payload.setIsPretrained(true);
        listener.receiveVector(payload, mock(com.rabbitmq.client.Channel.class), new org.springframework.amqp.core.Message(new byte[0]));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM evidence WHERE task_id = ?", Integer.class, task));
        assertEquals(1, rls.asTraining(() -> jdbc.queryForObject("SELECT count(*) FROM evidence WHERE task_id = ? AND provenance_class='SYNTHETIC'", Integer.class, task)));
    }

    @Test
    void hybridAndSpectralQueriesExecuteAgainstTheirIndexes() {
        String vector = "[" + String.join(",", Collections.nCopies(768, "0.1")) + "]";
        jdbc.update("INSERT INTO tactical_terrain(id,filename,latitude,longitude,ndvi,ndwi,brightness,embedding,embedding_model,embedding_version,model_revision,embedding_dimension,band_configuration) VALUES (?, ?, 48, 8, .4, .1, 500, CAST(? AS vector), ?, ?, ?, 768, ?)",
                UUID.randomUUID(), "integration-" + UUID.randomUUID(), vector, "ibm-nasa-geospatial/Prithvi-EO-1.0-100M", "1.1.0-s2-hls6-physical", "f3a9ea7a1723621b0aeceb4de993093704d712c5", "B02,B03,B04,B8A,B11,B12");
        for (String mode : List.of("HYBRID", "SPECTRAL_ONLY", "PRITHVI_ONLY")) {
            assertFalse(terrain.findNearestNeighborsNative(vector, 5, 0, null, mode, .4, .1, 500,
                    .7, .15, .1, .05, null, null, null, null, "ibm-nasa-geospatial/Prithvi-EO-1.0-100M",
                    "1.1.0-s2-hls6-physical", "f3a9ea7a1723621b0aeceb4de993093704d712c5", 768, "B02,B03,B04,B8A,B11,B12", null).isEmpty());
        }
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM pg_indexes WHERE indexname='idx_tactical_spectral_hnsw'", Integer.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void evidenceTrayRespectsTheRequestedInvestigation() {
        UUID first = investigation(), second = investigation();
        UUID local = insertEvidence(first, false), foreign = insertEvidence(second, false);
        var rows = (List<Evidence>) evidenceController.recent(first).getBody();
        assertNotNull(rows);
        assertEquals(List.of(local), rows.stream().map(Evidence::getId).toList());
        assertFalse(rows.stream().anyMatch(row -> foreign.equals(row.getId())));
    }
}
