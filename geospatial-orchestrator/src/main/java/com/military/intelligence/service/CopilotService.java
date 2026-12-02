package com.military.intelligence.service;

import com.military.intelligence.domain.CopilotOutput;
import com.military.intelligence.domain.Evidence;
import com.military.intelligence.domain.Hypothesis;
import com.military.intelligence.domain.StatementTag;
import com.military.intelligence.repository.CopilotOutputRepository;
import com.military.intelligence.repository.EvidenceRepository;
import com.military.intelligence.repository.HypothesisRepository;
import com.military.intelligence.repository.InvestigationRepository;
import com.military.intelligence.repository.TimelineEventRepository;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * deterministic, evidence-bound copilot. It rearranges stored rows
 * into summaries, proposals, and drafts — it cannot invent facts because every
 * sentence it emits is either a stored row restated with its id, or an
 * explicit INSUFFICIENT_EVIDENCE verdict. Generative models may only enter
 * through LlmProvider, behind the same validator.
 */
@Service
public class CopilotService {

    private final InvestigationRepository investigations;
    private final EvidenceRepository evidence;
    private final HypothesisRepository hypotheses;
    private final HypothesisService hypothesisService;
    private final GapService gaps;
    private final TimelineEventRepository events;
    private final CopilotOutputRepository outputs;
    private final StatementValidator validator;
    private final GroundingService grounding;

    @org.springframework.beans.factory.annotation.Autowired
    private RlsService rls;

    public CopilotService(InvestigationRepository investigations, EvidenceRepository evidence,
                          HypothesisRepository hypotheses, HypothesisService hypothesisService,
                          GapService gaps, TimelineEventRepository events,
                          CopilotOutputRepository outputs, StatementValidator validator,
                          GroundingService grounding) {
        this.investigations = investigations;
        this.evidence = evidence;
        this.hypotheses = hypotheses;
        this.hypothesisService = hypothesisService;
        this.gaps = gaps;
        this.events = events;
        this.outputs = outputs;
        this.validator = validator;
        this.grounding = grounding;
    }

    private void requireInvestigation(UUID id) {
        if (!investigations.existsById(id)) {
            throw new IllegalArgumentException("investigation not found");
        }
    }

    private CopilotOutput persist(UUID investigationId, String kind, String body) {
        CopilotOutput o = new CopilotOutput();
        o.setId(UUID.randomUUID());
        o.setInvestigationId(investigationId);
        o.setKind(kind);
        o.setBody(body);
        o.setCreatedAt(new Timestamp(System.currentTimeMillis()));
        return outputs.save(o);
    }

    public Map<String, Object> summarize(UUID investigationId) {
        requireInvestigation(investigationId);
        List<Evidence> evs = rls.asTraining(() -> evidence.findByInvestigationId(investigationId));
        List<Hypothesis> hyps = hypotheses.findByInvestigationId(investigationId);
        Map<String, Long> bySource = evs.stream()
                .collect(Collectors.groupingBy(e -> e.getSourceType() == null ? "UNKNOWN" : e.getSourceType(),
                        Collectors.counting()));
        Map<String, Long> byStrength = evs.stream()
                .collect(Collectors.groupingBy(e -> e.getStrength() == null ? "UNKNOWN" : e.getStrength(),
                        Collectors.counting()));
        long synthetic = evs.stream().filter(e -> Boolean.TRUE.equals(e.getSynthetic())).count();
        StringBuilder sb = new StringBuilder();
        sb.append("Investigation holds ").append(evs.size()).append(" evidence rows (")
                .append(synthetic).append(" synthetic), ").append(hyps.size()).append(" hypotheses. ");
        sb.append("Sources: ").append(bySource).append(". ");
        List<Map<String, Object>> conflicts = new ArrayList<>();
        for (Hypothesis h : hyps) {
            Map<String, Object> d = hypothesisService.detail(h.getId());
            if (Boolean.TRUE.equals(d.get("contradictionDetected"))) {
                conflicts.add(Map.of("hypothesisId", h.getId(), "statement", h.getStatement()));
            }
        }
        sb.append(conflicts.size()).append(" hypotheses show contradiction. ");
        Map<String, Object> out = new HashMap<>();
        out.put("tag", StatementTag.MODEL_INFERENCE.name());
        out.put("modelRef", "deterministic-copilot/1");
        out.put("text", sb.toString());
        out.put("evidenceCount", evs.size());
        out.put("bySource", bySource);
        out.put("byStrength", byStrength);
        out.put("conflictingHypotheses", conflicts);
        validator.validate(new StatementValidator.CheckedStatement(
                StatementTag.MODEL_INFERENCE, sb.toString(), List.of(), "deterministic-copilot/1"));
        persist(investigationId, "SUMMARY", sb.toString());
        return out;
    }

    public Map<String, Object> proposeGaps(UUID investigationId) {
        requireInvestigation(investigationId);
        List<Map<String, Object>> system = gaps.suggest(investigationId);
        List<Map<String, Object>> extra = new ArrayList<>();
        for (Hypothesis h : hypotheses.findByInvestigationId(investigationId)) {
            Map<String, Object> d = hypothesisService.detail(h.getId());
            int sup = ((List<?>) d.get("supports")).size();
            int con = ((List<?>) d.get("contradicts")).size();
            if (sup == 0 && con == 0) {
                extra.add(Map.of("kind", "HYPOTHESIS_COVERAGE",
                        "description", "Hypothesis has no linked evidence: " + h.getStatement(),
                        "hypothesisId", h.getId()));
            } else if (sup > 0 && con == 0) {
                extra.add(Map.of("kind", "HYPOTHESIS_COVERAGE",
                        "description", "Hypothesis has supporting but no contradicting evidence sought: "
                                + h.getStatement(),
                        "hypothesisId", h.getId()));
            }
        }
        persist(investigationId, "GAP_PROPOSALS", "system=" + system.size() + " hypothesis=" + extra.size());
        return Map.of("system", system, "hypothesisCoverage", extra);
    }

    public Map<String, Object> proposeHypotheses(UUID investigationId) {
        requireInvestigation(investigationId);
        // Events referenced here stay proposals, never adoptions.
        List<Map<String, Object>> proposals = new ArrayList<>();
        var allEvents = events.findByInvestigationIdOrderByObservedAtAsc(investigationId);
        for (var e : allEvents) {
            proposals.add(Map.of("kind", "EVENT_HYPOTHESIS",
                    "description", "Consider a hypothesis explaining event: " + e.getTitle(),
                    "eventId", e.getId()));
        }
        persist(investigationId, "HYPOTHESIS_PROPOSALS", "events=" + allEvents.size());
        return Map.of("proposals", proposals,
                "note", "Proposals only — adoption requires an analyst-created hypothesis");
    }

    /**
     * Draft assessment from analyst-selected hypotheses. Every factual sentence
     * cites stored evidence ids, re-checked against the investigation's current
     * evidence set; hypotheses with no evidence yield INSUFFICIENT_EVIDENCE.
     * The draft mirrors analyst-set statuses — it concludes nothing new.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> draft(UUID investigationId, List<UUID> hypothesisIds) {
        requireInvestigation(investigationId);
        List<StatementValidator.CheckedStatement> batch = new ArrayList<>();
        for (UUID hid : hypothesisIds) {
            Hypothesis hypothesis = hypotheses.findById(hid)
                    .orElseThrow(() -> new IllegalArgumentException("hypothesis not found"));
            if (!investigationId.equals(hypothesis.getInvestigationId())) {
                throw new IllegalArgumentException("hypothesis belongs to another investigation");
            }
            Map<String, Object> d = hypothesisService.detail(hid);
            List<Map<String, Object>> cited = new ArrayList<>();
            cited.addAll((List<Map<String, Object>>) d.get("supports"));
            cited.addAll((List<Map<String, Object>>) d.get("contradicts"));
            if (cited.isEmpty()) {
                String text = "Insufficient evidence to assess: " + d.get("statement");
                batch.add(new StatementValidator.CheckedStatement(
                        StatementTag.INSUFFICIENT_EVIDENCE, text, List.of(), null));
            } else {
                List<UUID> ids = new ArrayList<>();
                for (Map<String, Object> c : cited) {
                    ids.add(UUID.fromString(String.valueOf(c.get("evidenceId"))));
                }
                String text = "Hypothesis [" + d.get("status") + "]: " + d.get("statement")
                        + " — " + ((List<?>) d.get("supports")).size() + " supporting, "
                        + ((List<?>) d.get("contradicts")).size() + " contradicting.";
                batch.add(new StatementValidator.CheckedStatement(
                        StatementTag.SOURCE_FACT, text, ids, null));
            }
        }
        // Single gateway: existence + case-membership proven, audit persisted,
        // fabrication aborts the whole draft. Response shape unchanged.
        GroundingService.CheckedBatch checked = grounding.check(investigationId, "DRAFT", batch);
        List<Map<String, Object>> sentences = new ArrayList<>();
        int i = 0;
        for (UUID hid : hypothesisIds) {
            var s = checked.accepted().get(i++);
            Map<String, Object> m = new HashMap<>();
            m.put("tag", s.tag().name());
            m.put("text", s.text());
            if (s.tag() == StatementTag.SOURCE_FACT) {
                m.put("evidenceIds", s.evidenceIds().stream().map(UUID::toString).collect(Collectors.toList()));
            }
            m.put("hypothesisId", hid);
            sentences.add(m);
        }
        persist(investigationId, "ASSESSMENT_DRAFT", "sentences=" + sentences.size());
        return Map.of("sentences", sentences,
                "note", "Draft mirrors analyst-set statuses; adoption requires analyst review");
    }
}
