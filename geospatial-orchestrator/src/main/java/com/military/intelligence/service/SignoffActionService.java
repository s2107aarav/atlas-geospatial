package com.military.intelligence.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.military.intelligence.domain.Signoff;
import com.military.intelligence.repository.SignoffRepository;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * sign-off is a recorded analyst action, not a button that pretends.
 * A passing checklist signs APPROVED. A failing one signs only REJECTED, or
 * APPROVED_WITH_OVERRIDE when the analyst writes the reason into the record.
 * The frozen checklist travels with the decision so reviewers see exactly what
 * was true at decision time.
 */
@Service
public class SignoffActionService {

    public static final Set<String> DECISIONS = Set.of("APPROVE", "REJECT");

    private final SignoffService gate;
    private final SignoffRepository repo;
    private final JournalService journal;
    private final ObjectMapper mapper;

    public SignoffActionService(SignoffService gate, SignoffRepository repo,
                                JournalService journal, ObjectMapper mapper) {
        this.gate = gate;
        this.repo = repo;
        this.journal = journal;
        this.mapper = mapper;
    }

    public Signoff decide(UUID investigationId, String analyst, String decision, String overrideReason) {
        if (!DECISIONS.contains(decision)) {
            throw new IllegalArgumentException("decision must be APPROVE or REJECT");
        }
        if (analyst == null || analyst.isBlank()) {
            throw new IllegalArgumentException("sign-off requires a named analyst");
        }
        Map<String, Object> checklist = gate.checklist(investigationId);
        boolean pass = Boolean.TRUE.equals(checklist.get("pass"));
        String recorded;
        if ("REJECT".equals(decision)) {
            recorded = "REJECTED";
        } else if (pass) {
            recorded = "APPROVED";
        } else if (overrideReason != null && !overrideReason.isBlank()) {
            recorded = "APPROVED_WITH_OVERRIDE";
        } else {
            throw new IllegalStateException(
                    "Checklist is BLOCKED; sign-off needs an override reason or REJECT");
        }
        Signoff s = new Signoff();
        s.setId(UUID.randomUUID());
        s.setInvestigationId(investigationId);
        s.setAnalyst(analyst.trim());
        s.setDecision(recorded);
        try {
            s.setChecklist(mapper.writeValueAsString(checklist));
        } catch (Exception e) {
            throw new IllegalStateException("Checklist could not be frozen", e);
        }
        s.setOverrideReason("APPROVED_WITH_OVERRIDE".equals(recorded) ? overrideReason.trim() : null);
        s.setCreatedAt(new Timestamp(System.currentTimeMillis()));
        Signoff saved = repo.save(s);
        journal.appendQuiet(investigationId, analyst, "SIGNOFF",
                saved.getId() + " " + recorded);
        return saved;
    }

    public List<Signoff> history(UUID investigationId) {
        return repo.findByInvestigationIdOrderByCreatedAtDesc(investigationId);
    }
}
