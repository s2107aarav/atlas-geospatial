package com.military.intelligence.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * machine-checked finalization gate. Every check is a live query;
 * anything not computable (assertion-level citation audit — no assertion store
 * yet) is reported as MANUAL, never auto-passed. The gate advises; sign-off
 * itself stays an analyst action with journaling.
 */
@Service
public class SignoffService {

    @org.springframework.beans.factory.annotation.Autowired
    private RlsService rls;

    @PersistenceContext
    private EntityManager entityManager;

    private long count(String sql, UUID iid) {
        Object v = entityManager.createNativeQuery(sql).setParameter("iid", iid).getSingleResult();
        return ((Number) v).longValue();
    }

    public Map<String, Object> checklist(UUID iid) {
        List<Map<String, Object>> checks = new ArrayList<>();

        long hyps = count("SELECT COUNT(*) FROM hypothesis WHERE investigation_id = :iid", iid);
        checks.add(check("two-hypotheses", hyps >= 2, hyps + " hypotheses (need 2+)"));

        long untested = count(
                "SELECT COUNT(*) FROM hypothesis h WHERE h.investigation_id = :iid AND NOT EXISTS "
                + "(SELECT 1 FROM hypothesis_evidence he WHERE he.hypothesis_id = h.id "
                + "AND he.stance IN ('CONTRADICTS','NEUTRAL'))", iid);
        checks.add(check("each-hypothesis-tested", untested == 0,
                untested + " hypotheses without CONTRADICTS/NEUTRAL link"));

        long unadjudicated = count(
                "SELECT COUNT(*) FROM hypothesis h WHERE h.investigation_id = :iid AND h.status = 'OPEN' "
                + "AND EXISTS (SELECT 1 FROM v_hypothesis_conflicts c WHERE c.hypothesis_id = h.id)", iid);
        checks.add(check("contradictions-adjudicated", unadjudicated == 0,
                unadjudicated + " contradicted hypotheses still OPEN"));

        long openReqs = count(
                "SELECT COUNT(*) FROM requirement WHERE investigation_id = :iid AND status = 'OPEN'", iid);
        long openGaps = count(
                "SELECT COUNT(*) FROM collection_gap WHERE investigation_id = :iid AND status = 'OPEN'", iid);
        checks.add(check("uncovered-requirements-have-gaps", openReqs == 0 || openGaps > 0,
                openReqs + " open requirements, " + openGaps + " open gaps"));

        long taint = rls.asTraining(() -> count(
                "SELECT COUNT(*) FROM hypothesis_evidence he JOIN evidence e ON e.id = he.evidence_id "
                + "WHERE (e.synthetic = TRUE OR e.provenance_class = 'SYNTHETIC') AND he.hypothesis_id IN "
                + "(SELECT id FROM hypothesis WHERE investigation_id = :iid)", iid));
        checks.add(check("synthetic-taint-disclosed", taint == 0,
                taint + " synthetic-tainted hypothesis links (must be 0 or explicitly disclosed)"));

        boolean pass = checks.stream().allMatch(c -> Boolean.TRUE.equals(c.get("pass")));
        Map<String, Object> out = new HashMap<>();
        out.put("pass", pass);
        out.put("checks", checks);
        out.put("manual", List.of(
                "assertion-level citation audit (no assertion store yet — review drafts by hand)",
                "georef/temporal quality propagation into spatial claims (spot-check)"));
        return out;
    }

    private static Map<String, Object> check(String id, boolean pass, String detail) {
        Map<String, Object> c = new HashMap<>();
        c.put("id", id);
        c.put("pass", pass);
        c.put("detail", detail);
        return c;
    }
}
