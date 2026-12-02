package com.military.intelligence.service;

import com.military.intelligence.domain.GroundingAudit;
import com.military.intelligence.domain.StatementTag;
import com.military.intelligence.repository.GroundingAuditRepository;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
/**
 * the single gateway every generative output passes through.
 * Each statement is grounded (cited ids must exist in the case); the batch
 * audit is persisted BEFORE returning; any fabrication aborts the whole
 * call AND records the attempt (invalid > 0). Rates come from stored rows.
 */
@Service
public class GroundingService {

    private final StatementValidator validator;
    private final GroundingAuditRepository audits;
    private final GroundingAuditWriter auditWriter;

    public GroundingService(StatementValidator validator, GroundingAuditRepository audits, GroundingAuditWriter auditWriter) {
        this.validator = validator;
        this.audits = audits;
        this.auditWriter = auditWriter;
    }

    public record CheckedBatch(List<StatementValidator.CheckedStatement> accepted,
                               List<Map<UUID, String>> tiers) {}

    /**
     * Validate + audit one generative batch. Fail-closed: invalid>0 throws
     * after persisting the attempt. Returns accepted statements with tiers.
     */
    public CheckedBatch check(UUID investigationId, String source,
                              List<StatementValidator.CheckedStatement> statements) {
        if (!List.of("DRAFT", "LLM", "ASSESSMENT", "CHAT").contains(source)) {
            throw new IllegalArgumentException("unknown grounding source: " + source);
        }
        List<StatementValidator.CheckedStatement> accepted = new ArrayList<>();
        List<Map<UUID, String>> tiers = new ArrayList<>();
        int cited = 0, refused = 0, invalid = 0;
        List<String> failures = new ArrayList<>();
        for (var s : statements) {
            try {
                var g = validator.validateGrounded(investigationId, s);
                accepted.add(s);
                tiers.add(g.tiers());
                if (s.tag() == StatementTag.SOURCE_FACT) cited++;
                if (s.tag() == StatementTag.INSUFFICIENT_EVIDENCE) refused++;
            } catch (IllegalArgumentException | IllegalStateException e) {
                invalid++;
                failures.add(e.getMessage());
            }
        }
        GroundingAudit row = new GroundingAudit();
        row.setId(UUID.randomUUID());
        row.setInvestigationId(investigationId);
        row.setSource(source);
        row.setStatements(statements.size());
        row.setCited(cited);
        row.setRefused(refused);
        row.setInvalid(invalid);
        row.setCreatedAt(new Timestamp(System.currentTimeMillis()));
        auditWriter.persist(row);
        if (invalid > 0) {
            throw new IllegalStateException("Unsupported claim rejected (" + invalid + "): "
                    + String.join("; ", failures.stream().limit(3).toList()));
        }
        return new CheckedBatch(accepted, tiers);
    }

    /** Rates from stored audit rows. Null denominators stay null, never zero-filled. */
    public Map<String, Object> metrics(UUID investigationId) {        List<GroundingAudit> rows = audits.findByInvestigationId(investigationId);
        int statements = 0, cited = 0, refused = 0, invalid = 0, batches = rows.size();
        Map<String, Integer> bySource = new LinkedHashMap<>();
        for (var r : rows) {
            statements += nz(r.getStatements());
            cited += nz(r.getCited());
            refused += nz(r.getRefused());
            invalid += nz(r.getInvalid());
            bySource.put(r.getSource(), bySource.getOrDefault(r.getSource(), 0) + 1);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("batches", batches);
        out.put("statements", statements);
        out.put("cited", cited);
        out.put("refused", refused);
        out.put("invalid", invalid);
        out.put("attributionRate", statements == 0 ? null : round4((double) cited / statements));
        out.put("refusalRate", statements == 0 ? null : round4((double) refused / statements));
        out.put("unsupportedRate", statements == 0 ? null : round4((double) invalid / statements));
        out.put("citationValidity", (cited + invalid) == 0 ? null
                : round4((double) cited / (cited + invalid)));
        out.put("bySource", bySource);
        return out;
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }

    /**
     * Generative path: fetch statements from the provider, parse into typed
     * statements (fail-closed on malformed output), then run the same
     * existence/case gateway. Fabricated citations die here with an audit
     * trail — they can never reach storage or the UI.
     */
    public CheckedBatch groundedDraft(UUID investigationId, LlmProvider provider,
                                      Map<String, Object> investigationJson) {
        if (provider == null || !provider.isConfigured()) {
            throw new IllegalStateException("no generative model configured");
        }
        List<Map<String, Object>> raw = provider.draftFromInvestigation(investigationJson);
        if (raw == null || raw.isEmpty()) {
            throw new IllegalStateException("generative model returned no statements");
        }
        List<StatementValidator.CheckedStatement> statements = new ArrayList<>();
        for (Map<String, Object> s : raw) {
            StatementTag tag;
            try {
                tag = StatementTag.valueOf(String.valueOf(s.get("tag")));
            } catch (Exception e) {
                throw new IllegalStateException("generative statement with bad tag rejected");
            }
            Object ids = s.getOrDefault("evidenceIds", List.of());
            List<UUID> evIds = new ArrayList<>();
            if (ids instanceof List<?> l) {
                for (Object o : l) {
                    try {
                        evIds.add(UUID.fromString(String.valueOf(o)));
                    } catch (Exception e) {
                        throw new IllegalStateException("generative statement with malformed evidence id rejected");
                    }
                }
            }
            Object mr = s.get("modelRef");
            statements.add(new StatementValidator.CheckedStatement(
                    tag, String.valueOf(s.get("text")), evIds,
                    mr == null ? null : String.valueOf(mr)));
        }
        return check(investigationId, "LLM", statements);
    }
}
