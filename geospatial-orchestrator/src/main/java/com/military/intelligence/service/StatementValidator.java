package com.military.intelligence.service;

import com.military.intelligence.domain.Evidence;
import com.military.intelligence.domain.StatementTag;
import com.military.intelligence.repository.EvidenceRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Enforces statement typing: SOURCE_FACT must cite stored evidence,
 * MODEL_INFERENCE must name its model/method, unsupported claims are
 * INSUFFICIENT_EVIDENCE. Phase 10: validateGrounded additionally proves
 * every cited id EXISTS and belongs to the case (fabricated citations
 * fail closed); tiers of cited rows are reported, never silently dropped.
 */
@Service
public class StatementValidator {

    public record CheckedStatement(StatementTag tag, String text, List<UUID> evidenceIds, String modelRef) {}

    public record GroundedStatement(CheckedStatement statement, Map<UUID, String> tiers) {}

    public CheckedStatement validate(CheckedStatement s) {
        if (s == null || s.text() == null || s.text().isBlank()) {
            throw new IllegalArgumentException("Statement text is required");
        }
        if (s.tag() == null) {
            throw new IllegalArgumentException("Statement tag is required");
        }
        switch (s.tag()) {
            case SOURCE_FACT -> {
                if (s.evidenceIds() == null || s.evidenceIds().isEmpty()) {
                    throw new IllegalArgumentException("SOURCE_FACT must cite at least one evidence id");
                }
            }
            case MODEL_INFERENCE -> {
                if (s.modelRef() == null || s.modelRef().isBlank()) {
                    throw new IllegalArgumentException("MODEL_INFERENCE must name model/method");
                }
            }
            case ANALYST_ASSESSMENT, INSUFFICIENT_EVIDENCE -> {
                // Analyst judgment needs no citation; insufficiency is itself the honest output.
            }
        }
        return s;
    }

    private final EvidenceRepository evidence;

    @org.springframework.beans.factory.annotation.Autowired
    public StatementValidator(EvidenceRepository evidence) {
        this.evidence = evidence;
    }

    /** Test-only: shape validation works without a repository; grounded validation refuses. */
    public StatementValidator() {
        this.evidence = null;
    }

    /**
     * Grounded validation: shape check PLUS existence + case-membership of
     * every cited id. Missing ids and foreign-case ids throw (fail closed —
     * the whole batch is rejected, not partially served). Returns cited
     * rows' provenance tiers so callers can label synthetic context.
     */
    public GroundedStatement validateGrounded(UUID investigationId, CheckedStatement s) {
        validate(s);
        if (evidence == null) {
            throw new IllegalStateException("Grounded validation needs an evidence repository");
        }
        List<UUID> ids = s.evidenceIds() == null ? List.of() : s.evidenceIds();
        if (ids.isEmpty()) return new GroundedStatement(s, Map.of());
        if (ids.stream().anyMatch(java.util.Objects::isNull)) {
            throw new IllegalArgumentException("Evidence ids cannot contain null");
        }
        Set<UUID> unique = new HashSet<>(ids);
        List<Evidence> rows = evidence.findAllById(unique);
        if (rows.size() != unique.size()) {
            Set<UUID> found = new HashSet<>();
            for (Evidence e : rows) found.add(e.getId());
            List<UUID> missing = new ArrayList<>();
            for (UUID id : unique) if (!found.contains(id)) missing.add(id);
            throw new IllegalStateException("Cited evidence does not exist: "
                    + missing.stream().map(u -> u.toString().substring(0, 8)).toList());
        }
        Map<UUID, String> tiers = new java.util.LinkedHashMap<>();
        List<UUID> foreign = new ArrayList<>();
        for (Evidence e : rows) {
            if (e.getInvestigationId() == null || !e.getInvestigationId().equals(investigationId)) {
                foreign.add(e.getId());
            }
            tiers.put(e.getId(), e.getProvenanceClass() == null ? "UNVERIFIED" : e.getProvenanceClass());
        }
        if (!foreign.isEmpty()) {
            throw new IllegalStateException("Draft cites evidence outside this investigation: "
                    + foreign.stream().map(u -> u.toString().substring(0, 8)).toList());
        }
        return new GroundedStatement(s, tiers);
    }
}
