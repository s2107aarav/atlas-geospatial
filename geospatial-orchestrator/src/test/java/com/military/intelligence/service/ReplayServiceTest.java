package com.military.intelligence.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ReplayServiceTest {

    private ReplayService service(EntityManager em) {
        ReplayService svc = new ReplayService(new ObjectMapper());
        try {
            var f = ReplayService.class.getDeclaredField("entityManager");
            f.setAccessible(true);
            f.set(svc, em);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        return svc;
    }

    /** EM returns canned row_to_json strings per table. */
    private ReplayService emWith(Map<String, List<String>> tableRows) {
        EntityManager em = Mockito.mock(EntityManager.class);
        Mockito.when(em.createNativeQuery(Mockito.anyString())).thenAnswer(i -> {
            String sql = i.getArgument(0);
            Query q = Mockito.mock(Query.class);
            Mockito.when(q.setParameter(Mockito.anyString(), Mockito.any())).thenReturn(q);
            String table = ReplayService.TABLES.stream()
                    .map(ReplayService.TableSpec::table)
                    .filter(t -> sql.startsWith("SELECT row_to_json(t) FROM " + t + " t WHERE "))
                    .findFirst().orElse("?");
            Mockito.when(q.getResultList()).thenReturn(
                    new ArrayList<>(tableRows.getOrDefault(table, List.of())));
            Mockito.when(q.executeUpdate()).thenReturn(1);
            return q;
        });
        return service(em);
    }

    private static String row(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        try {
            return new ObjectMapper().writeValueAsString(m);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private Map<String, List<String>> bundle(UUID iid, UUID ev, UUID ent) {
        Map<String, List<String>> t = new LinkedHashMap<>();
        for (var spec : ReplayService.TABLES) t.put(spec.table(), new ArrayList<>());
        t.get("investigation").add(row("id", iid, "title", "Q", "question", "Q?",
                "status", "OPEN", "created_at", "2024-06-01T00:00:00+00"));
        t.get("evidence").add(row("id", ev, "investigation_id", iid,
                "source_type", "DOCUMENT", "sha256", "abc", "chain_hash", "def",
                "provenance_class", "REAL", "created_at", "2024-06-02T00:00:00+00"));
        t.get("entity").add(row("id", ent, "investigation_id", iid, "kind", "FACILITY",
                "canonical_name", "Quarry", "resolution", "UNRESOLVED",
                "created_at", "2024-06-03T00:00:00+00"));
        t.get("entity_evidence").add(row("entity_id", ent, "evidence_id", ev,
                "relation", "MENTIONS"));
        String actor = "analyst";
        java.sql.Timestamp jat = java.sql.Timestamp.from(
                java.time.Instant.parse("2024-06-01T00:00:01Z"));
        String h1 = JournalService.chainHash(null, iid, actor, "CREATE", "opened", jat);
        t.get("investigation_journal").add(row("id", UUID.randomUUID(), "investigation_id", iid,
                "actor", actor, "action", "CREATE", "detail", "opened",
                "prev_hash", null, "hash", h1, "created_at", "2024-06-01T00:00:01+00"));
        return t;
    }

    @Test
    void exportShapeAndStableHash() {
        UUID iid = UUID.randomUUID(), ev = UUID.randomUUID(), ent = UUID.randomUUID();
        var svc = emWith(bundle(iid, ev, ent));
        var b1 = svc.exportBundle(iid);
        assertEquals("replay/2", b1.get("version"));
        assertEquals(iid.toString(), b1.get("investigationId"));
        var b2 = svc.exportBundle(iid);
        assertEquals(b1.get("bundleHash"), b2.get("bundleHash"));
        assertEquals(1, ((Map<?, ?>) b1.get("counts")).get("evidence"));
        assertTrue(b1.get("modelVersions") instanceof List);
    }

    @Test
    void verifyAcceptsAndRejectsTamper() {
        UUID iid = UUID.randomUUID(), ev = UUID.randomUUID(), ent = UUID.randomUUID();
        var svc = emWith(bundle(iid, ev, ent));
        var bundle = svc.exportBundle(iid);
        assertEquals(true, svc.verifyBundle(bundle).get("valid"));

        // tamper: drop the evidence row -> FK break
        @SuppressWarnings("unchecked")
        Map<String, List<Map<String, Object>>> tables =
                (Map<String, List<Map<String, Object>>>) bundle.get("tables");
        tables.get("evidence").clear();
        var v = svc.verifyBundle(bundle);
        assertEquals(false, v.get("valid"));
        assertTrue(v.get("problems").toString().contains("hash"));
    }

    @Test
    void journalTamperDetected() {
        UUID iid = UUID.randomUUID(), ev = UUID.randomUUID(), ent = UUID.randomUUID();
        var svc = emWith(bundle(iid, ev, ent));
        var bundle = svc.exportBundle(iid);
        @SuppressWarnings("unchecked")
        Map<String, List<Map<String, Object>>> tables =
                (Map<String, List<Map<String, Object>>>) bundle.get("tables");
        // recompute bundle hash after edit so the failure is attributed to the journal check
        tables.get("investigation_journal").get(0).put("detail", "rewritten history");
        bundle.put("bundleHash", svc.bundleHash(tables));
        var v = svc.verifyBundle(bundle);
        assertEquals(false, v.get("valid"));
        assertTrue(v.get("problems").toString().contains("journal"));
    }

    @Test
    void verifyRejectsIncompleteManifestEvenWithMatchingHash() {
        var svc = emWith(Map.of());
        Map<String, Object> bundle = new LinkedHashMap<>();
        bundle.put("version", "replay/2");
        bundle.put("investigationId", UUID.randomUUID().toString());
        var tables = Map.of("evidence", List.<Map<String, Object>>of(
                Map.of("id", UUID.randomUUID().toString())));
        bundle.put("tables", tables);
        bundle.put("bundleHash", svc.bundleHash(tables));
        assertEquals(false, svc.verifyBundle(bundle).get("valid"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void frozenEightCaseReplayBenchmark() {
        UUID iid = UUID.randomUUID(), ev = UUID.randomUUID(), ent = UUID.randomUUID();
        var svc = emWith(bundle(iid, ev, ent));
        var pristine = svc.exportBundle(iid);
        ObjectMapper mapper = new ObjectMapper();
        List<Map<String, Object>> cases = new ArrayList<>();

        cases.add(Map.of("name", "untouched", "bundle", pristine, "expected", true));

        Map<String, Object> edited = mapper.convertValue(pristine, Map.class);
        ((Map<String, List<Map<String, Object>>>) edited.get("tables"))
                .get("evidence").get(0).put("sha256", "edited");
        cases.add(Map.of("name", "edited-row", "bundle", edited, "expected", false));

        Map<String, Object> missing = mapper.convertValue(pristine, Map.class);
        ((Map<String, List<Map<String, Object>>>) missing.get("tables")).get("evidence").clear();
        cases.add(Map.of("name", "missing-row", "bundle", missing, "expected", false));

        Map<String, Object> reordered = mapper.convertValue(pristine, Map.class);
        var reorderedTables = (Map<String, List<Map<String, Object>>>) reordered.get("tables");
        Map<String, Object> second = new LinkedHashMap<>(reorderedTables.get("evidence").get(0));
        second.put("id", UUID.randomUUID().toString());
        reorderedTables.get("evidence").add(second);
        reordered.put("bundleHash", svc.bundleHash(reorderedTables));
        java.util.Collections.reverse(reorderedTables.get("evidence"));
        cases.add(Map.of("name", "reordered-row", "bundle", reordered, "expected", false));

        Map<String, Object> alteredHash = mapper.convertValue(pristine, Map.class);
        alteredHash.put("bundleHash", "0".repeat(64));
        cases.add(Map.of("name", "altered-hash", "bundle", alteredHash, "expected", false));

        Map<String, Object> badVersion = mapper.convertValue(pristine, Map.class);
        badVersion.put("version", "replay/999");
        cases.add(Map.of("name", "incompatible-version", "bundle", badVersion, "expected", false));

        Map<String, Object> brokenFk = mapper.convertValue(pristine, Map.class);
        var fkTables = (Map<String, List<Map<String, Object>>>) brokenFk.get("tables");
        fkTables.get("entity_evidence").get(0).put("evidence_id", UUID.randomUUID().toString());
        brokenFk.put("bundleHash", svc.bundleHash(fkTables));
        cases.add(Map.of("name", "broken-foreign-key", "bundle", brokenFk, "expected", false));

        Map<String, Object> journalEdit = mapper.convertValue(pristine, Map.class);
        var journalTables = (Map<String, List<Map<String, Object>>>) journalEdit.get("tables");
        journalTables.get("investigation_journal").get(0).put("detail", "rewritten");
        journalEdit.put("bundleHash", svc.bundleHash(journalTables));
        cases.add(Map.of("name", "modified-journal-chain", "bundle", journalEdit, "expected", false));

        int correct = 0;
        for (Map<String, Object> c : cases) {
            boolean actual = Boolean.TRUE.equals(
                    svc.verifyBundle((Map<String, Object>) c.get("bundle")).get("valid"));
            boolean expected = Boolean.TRUE.equals(c.get("expected"));
            if (actual == expected) correct++;
            assertEquals(expected, actual, "replay case: " + c.get("name"));
        }
        System.out.println("REPLAY_BENCH_V1 correct=" + correct + "/" + cases.size());
        assertEquals(8, correct);
    }
}
