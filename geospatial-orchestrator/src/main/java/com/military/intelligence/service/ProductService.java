package com.military.intelligence.service;

import com.military.intelligence.repository.CollectionGapRepository;
import com.military.intelligence.repository.EvidenceRepository;
import com.military.intelligence.repository.HypothesisRepository;
import com.military.intelligence.repository.InvestigationRepository;
import com.military.intelligence.repository.RequirementRepository;
import com.military.intelligence.repository.ResolvedEntityRepository;
import com.military.intelligence.repository.SignoffRepository;
import com.military.intelligence.repository.TimelineEventRepository;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Investigation-level evidence pack (E5-lite): every section the product shows,
 * exported as one manifest a third party can re-derive claims from. Capped at
 * 500 evidence rows with an explicit truncated flag — silent truncation would
 * be a verifiability lie.
 */
@Service
public class ProductService {

    private static final int EVIDENCE_CAP = 500;

    private final InvestigationRepository investigations;
    private final EvidenceRepository evidence;
    private final HypothesisRepository hypotheses;
    private final HypothesisService hypothesisService;
    private final CollectionGapRepository gaps;
    private final TimelineEventRepository events;
    private final ResolvedEntityRepository entities;
    private final RequirementRepository requirements;
    private final SignoffRepository signoffs;
    private final JournalService journal;
    private final MetricsService metrics;

    public ProductService(InvestigationRepository investigations, EvidenceRepository evidence,
                          HypothesisRepository hypotheses, HypothesisService hypothesisService,
                          CollectionGapRepository gaps, TimelineEventRepository events,
                          ResolvedEntityRepository entities, RequirementRepository requirements,
                          SignoffRepository signoffs, JournalService journal, MetricsService metrics) {
        this.investigations = investigations;
        this.evidence = evidence;
        this.hypotheses = hypotheses;
        this.hypothesisService = hypothesisService;
        this.gaps = gaps;
        this.events = events;
        this.entities = entities;
        this.requirements = requirements;
        this.signoffs = signoffs;
        this.journal = journal;
        this.metrics = metrics;
    }

    public Map<String, Object> product(UUID investigationId) {
        var inv = investigations.findById(investigationId)
                .orElseThrow(() -> new IllegalArgumentException("investigation not found"));
        Map<String, Object> out = new HashMap<>();
        out.put("investigation", Map.of("id", inv.getId(), "title", inv.getTitle(),
                "question", inv.getQuestion(), "status", inv.getStatus()));
        var evs = evidence.findByInvestigationId(investigationId);
        out.put("evidenceTruncated", evs.size() > EVIDENCE_CAP);
        out.put("evidence", evs.stream().limit(EVIDENCE_CAP).toList());
        var hyps = hypotheses.findByInvestigationId(investigationId);
        out.put("hypotheses", hyps.stream().map(h -> hypothesisService.detail(h.getId())).toList());
        out.put("gaps", gaps.findByInvestigationId(investigationId));
        out.put("events", events.findByInvestigationIdOrderByObservedAtAsc(investigationId));
        out.put("entities", entities.findByInvestigationId(investigationId));
        out.put("requirements", requirements.findByInvestigationIdOrderByCodeAsc(investigationId));
        out.put("signoffs", signoffs.findByInvestigationIdOrderByCreatedAtDesc(investigationId));
        out.put("journal", journal.list(investigationId));
        out.put("journalVerify", journal.verify(investigationId));
        out.put("metrics", metrics.investigationMetrics(investigationId));
        out.put("reproducibility", Map.of(
                "note", "Prithvi-EO-1.0-100M pinned f3a9ea7a1723621b0aeceb4de993093704d712c5; "
                        + "per-evidence model revisions in transform chains; STAC ids where collected"));
        return out;
    }

    public List<?> evidenceForVerifier(UUID investigationId) {
        return evidence.findByInvestigationId(investigationId);
    }
}
