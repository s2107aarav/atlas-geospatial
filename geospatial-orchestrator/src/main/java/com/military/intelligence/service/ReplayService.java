package com.military.intelligence.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Exports and verifies the visible investigation ledger as a replay/2 snapshot. */
@Service
public class ReplayService {

    public static final String VERSION = "replay/2";

    /** Export order = dependency order = import order. */
    static final List<TableSpec> TABLES = List.of(
            new TableSpec("investigation", "id = :iid", null),
            new TableSpec("requirement", "investigation_id = :iid", "created_at, id"),
            new TableSpec("evidence", "investigation_id = :iid", "chain_sequence NULLS LAST, created_at, id"),
            new TableSpec("entity", "investigation_id = :iid", "created_at, id"),
            new TableSpec("entity_alias", "entity_id IN (SELECT id FROM entity WHERE investigation_id = :iid)", "entity_id, alias"),
            new TableSpec("entity_evidence", "entity_id IN (SELECT id FROM entity WHERE investigation_id = :iid) AND evidence_id IN (SELECT id FROM evidence WHERE investigation_id = :iid)", "entity_id, evidence_id"),
            new TableSpec("event", "investigation_id = :iid", "created_at, id"),
            new TableSpec("event_evidence", "event_id IN (SELECT id FROM event WHERE investigation_id = :iid) AND evidence_id IN (SELECT id FROM evidence WHERE investigation_id = :iid)", "event_id, evidence_id"),
            new TableSpec("hypothesis", "investigation_id = :iid", "created_at, id"),
            new TableSpec("hypothesis_evidence", "hypothesis_id IN (SELECT id FROM hypothesis WHERE investigation_id = :iid) AND evidence_id IN (SELECT id FROM evidence WHERE investigation_id = :iid)", "hypothesis_id, evidence_id"),
            new TableSpec("ach_cell", "hypothesis_id IN (SELECT id FROM hypothesis WHERE investigation_id = :iid) AND evidence_id IN (SELECT id FROM evidence WHERE investigation_id = :iid)", "hypothesis_id, evidence_id"),
            new TableSpec("collection_gap", "investigation_id = :iid", "created_at, id"),
            new TableSpec("planned_action", "investigation_id = :iid", "created_at, id"),
            new TableSpec("grounding_audit", "investigation_id = :iid", "created_at, id"),
            new TableSpec("copilot_output", "investigation_id = :iid", "created_at, id"),
            new TableSpec("investigation_journal", "investigation_id = :iid", "created_at, id"),
            new TableSpec("signoff", "investigation_id = :iid", "created_at, id"),
            new TableSpec("stac_scene", "investigation_id = :iid", "created_at, id"),
            new TableSpec("evidence_promotion", "evidence_id IN (SELECT id FROM evidence WHERE investigation_id = :iid)", "evidence_id"),
            new TableSpec("assessment_claim", "investigation_id = :iid", "created_at, id"));

    record TableSpec(String table, String where, String orderBy) {}

    @PersistenceContext
    private EntityManager entityManager;

    private final ObjectMapper mapper;

    public ReplayService(ObjectMapper mapper) {
        this.mapper = mapper.copy();
        this.mapper.configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
    }

    @SuppressWarnings("unchecked")
    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String, Object> exportBundle(UUID iid) {
        Map<String, List<Map<String, Object>>> tables = new LinkedHashMap<>();
        for (TableSpec t : TABLES) {
            String sql = "SELECT row_to_json(t) FROM " + t.table() + " t WHERE " + t.where()
                    + (t.orderBy() == null ? "" : " ORDER BY " + t.orderBy());
            List<Object> rows = entityManager.createNativeQuery(sql)
                    .setParameter("iid", iid).getResultList();
            List<Map<String, Object>> parsed = new ArrayList<>();
            for (Object r : rows) {
                try {
                    parsed.add(mapper.readValue(String.valueOf(r),
                            new TypeReference<Map<String, Object>>() {}));
                } catch (Exception e) {
                    throw new IllegalStateException("row_to_json unparseable for " + t.table());
                }
            }
            tables.put(t.table(), parsed);
        }
        Map<String, Object> bundle = new LinkedHashMap<>();
        bundle.put("version", VERSION);
        bundle.put("exportedAt", new Timestamp(System.currentTimeMillis()).toString());
        bundle.put("investigationId", iid.toString());
        bundle.put("tables", tables);
        bundle.put("counts", countMap(tables));
        bundle.put("modelVersions", modelVersions(tables));
        bundle.put("bundleHash", bundleHash(tables));
        return bundle;
    }

    static Map<String, Integer> countMap(Map<String, List<Map<String, Object>>> tables) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (var e : tables.entrySet()) out.put(e.getKey(), e.getValue().size());
        return out;
    }

    static List<String> modelVersions(Map<String, List<Map<String, Object>>> tables) {
        Set<String> out = new java.util.TreeSet<>();
        for (Map<String, Object> r : tables.getOrDefault("evidence", List.of())) {
            if (r.get("model_id") != null) {
                out.add(r.get("model_id") + "@" + r.get("model_revision"));
            }
        }
        return new ArrayList<>(out);
    }

    /** Canonical hash over tables only (metadata excluded so re-exports match). */
    String bundleHash(Map<String, List<Map<String, Object>>> tables) {
        try {
            String canonical = mapper.writeValueAsString(tables);
            byte[] h = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : h) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("Hash unavailable", e);
        }
    }

    /** Verify a bundle offline: hash, FK closure, journal chain. No DB writes. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> verifyBundle(Map<String, Object> bundle) {
        List<Map<String, Object>> problems = new ArrayList<>();
        if (!VERSION.equals(bundle.get("version"))) {
            problems.add(problem("version", "unsupported bundle version: " + bundle.get("version")));
            return result(false, problems);
        }
        Set<String> supportedTables = TABLES.stream().map(TableSpec::table)
                .collect(java.util.stream.Collectors.toSet());
        if (!(bundle.get("tables") instanceof Map<?, ?> rawTables)
                || !rawTables.keySet().equals(supportedTables)
                || rawTables.values().stream().anyMatch(value ->
                        !(value instanceof List<?> rows) || rows.stream().anyMatch(row -> !(row instanceof Map<?, ?>)))) {
            problems.add(problem("shape", "expected a replay/2 table manifest with arrays of rows"));
            return result(false, problems);
        }
        var tables = (Map<String, List<Map<String, Object>>>) rawTables;
        String expect = String.valueOf(bundle.get("bundleHash"));
        String actual;
        try {
            actual = bundleHash(tables);
        } catch (Exception e) {
            problems.add(problem("hash", "unhashable: " + e.getMessage()));
            return result(false, problems);
        }
        if (!expect.equals(actual)) {
            problems.add(problem("hash", "bundleHash mismatch: content was edited or corrupted"));
        }
        List<Map<String, Object>> investigation = tables.get("investigation");
        UUID iid;
        try {
            iid = UUID.fromString(String.valueOf(bundle.get("investigationId")));
            if (!iid.toString().equals(bundle.get("investigationId")) || investigation.size() != 1
                    || !iid.toString().equals(investigation.get(0).get("id"))) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException e) {
            problems.add(problem("shape", "investigationId must match the single investigation row"));
            return result(false, problems);
        }
        if (!countMap(tables).equals(bundle.get("counts"))
                || !modelVersions(tables).equals(bundle.get("modelVersions"))) {
            problems.add(problem("shape", "counts or modelVersions do not match the tables"));
        }
        for (TableSpec spec : TABLES) {
            if (spec.where().equals("investigation_id = :iid")) {
                for (var row : tables.get(spec.table())) {
                    if (!iid.toString().equals(row.get("investigation_id"))) {
                        problems.add(problem("fk", spec.table() + " row belongs outside the investigation"));
                    }
                }
            }
        }
        checkFk(tables, problems, "entity", "merged_into", "entity", "id");
        checkFk(tables, problems, "entity_alias", "entity_id", "entity", "id");
        checkFk(tables, problems, "entity_evidence", "evidence_id", "evidence", "id");
        checkFk(tables, problems, "entity_evidence", "entity_id", "entity", "id");
        checkFk(tables, problems, "event_evidence", "evidence_id", "evidence", "id");
        checkFk(tables, problems, "event_evidence", "event_id", "event", "id");
        checkFk(tables, problems, "hypothesis_evidence", "evidence_id", "evidence", "id");
        checkFk(tables, problems, "hypothesis_evidence", "hypothesis_id", "hypothesis", "id");
        checkFk(tables, problems, "ach_cell", "evidence_id", "evidence", "id");
        checkFk(tables, problems, "ach_cell", "hypothesis_id", "hypothesis", "id");
        checkFk(tables, problems, "evidence_promotion", "evidence_id", "evidence", "id");
        checkFk(tables, problems, "planned_action", "gap_id", "collection_gap", "id");
        checkArrayFk(tables, problems, "planned_action", "hypothesis_ids", "hypothesis", "id");
        checkArrayFk(tables, problems, "planned_action", "result_evidence_ids", "evidence", "id");
        checkArrayFk(tables, problems, "assessment_claim", "evidence_ids", "evidence", "id");
        List<Map<String, Object>> journal = tables.get("investigation_journal");
        String prev = null;
        for (Map<String, Object> row : journal) {
            try {
                // row_to_json renders timestamptz ISO; epoch millis must match
                // JournalService.chainHash(at.getTime()) exactly.
                long millis = java.time.OffsetDateTime.parse(String.valueOf(row.get("created_at")))
                        .toInstant().toEpochMilli();
                Timestamp at = new Timestamp(millis);
                String expectH = JournalService.chainHash(prev, iid,
                        String.valueOf(row.get("actor")), String.valueOf(row.get("action")),
                        row.get("detail") == null ? "" : String.valueOf(row.get("detail")), at);
                if (!java.util.Objects.equals(prev, row.get("prev_hash"))
                        || !expectH.equals(row.get("hash"))) {
                    problems.add(problem("journal", "chain broken at " + row.get("id")));
                    break;
                }
                prev = String.valueOf(row.get("hash"));
            } catch (Exception e) {
                problems.add(problem("journal", "unverifiable row " + row.get("id")));
                break;
            }
        }
        return result(problems.isEmpty(), problems);
    }

    private static void checkFk(Map<String, List<Map<String, Object>>> tables,
                                List<Map<String, Object>> problems,
                                String fromTable, String fromCol, String toTable, String toCol) {
        Set<String> targets = new java.util.HashSet<>();
        for (Map<String, Object> r : tables.getOrDefault(toTable, List.of())) {
            if (r.get(toCol) != null) targets.add(String.valueOf(r.get(toCol)));
        }
        for (Map<String, Object> r : tables.getOrDefault(fromTable, List.of())) {
            boolean optional = fromCol.equals("merged_into") || fromCol.equals("gap_id");
            if (!(optional && r.get(fromCol) == null) && !targets.contains(String.valueOf(r.get(fromCol)))) {
                problems.add(problem("fk", fromTable + "." + fromCol + "=" + r.get(fromCol)
                        + " has no " + toTable + " row"));
            }
        }
    }

    private static void checkArrayFk(Map<String, List<Map<String, Object>>> tables,
                                     List<Map<String, Object>> problems,
                                     String fromTable, String fromCol, String toTable, String toCol) {
        Set<String> targets = new java.util.HashSet<>();
        for (Map<String, Object> r : tables.getOrDefault(toTable, List.of())) {
            if (r.get(toCol) != null) targets.add(String.valueOf(r.get(toCol)));
        }
        for (Map<String, Object> r : tables.getOrDefault(fromTable, List.of())) {
            Object val = r.get(fromCol);
            if (val instanceof List) {
                for (Object id : (List<?>) val) {
                    if (id == null || !targets.contains(String.valueOf(id))) {
                        problems.add(problem("fk", fromTable + "." + fromCol + " contains " + id
                                + " which has no " + toTable + " row"));
                    }
                }
            } else if (val != null || fromTable.equals("assessment_claim")) {
                problems.add(problem("shape", fromTable + "." + fromCol + " must be an array"));
            }
        }
    }

    private static Map<String, Object> problem(String check, String detail) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("check", check);
        m.put("detail", detail);
        return m;
    }

    private static Map<String, Object> result(boolean valid, List<Map<String, Object>> problems) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("valid", valid);
        m.put("problems", problems);
        return m;
    }

}
