package com.military.intelligence.service;

import com.military.intelligence.domain.PlannedAction;
import com.military.intelligence.repository.PlannedActionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.UUID;

/** Short transactions claim and finish actions; collectors run between them. */
@Service
public class PlannedActionLifecycle {
    private final PlannedActionRepository actions;
    private final JournalService journal;

    public PlannedActionLifecycle(PlannedActionRepository actions, JournalService journal) {
        this.actions = actions;
        this.journal = journal;
    }

    @Transactional
    public PlannedAction claim(UUID investigationId, UUID actionId) {
        PlannedAction p = actions.findForUpdate(actionId)
                .orElseThrow(() -> new IllegalArgumentException("action not found"));
        if (investigationId == null || !investigationId.equals(p.getInvestigationId())) {
            throw new IllegalArgumentException("action belongs to another investigation");
        }
        if (!"APPROVED".equals(p.getStatus())) {
            throw new IllegalArgumentException("only APPROVED actions execute (status=" + p.getStatus() + ")");
        }
        p.setStatus("EXECUTING");
        actions.save(p);
        journal.appendQuiet(investigationId, p.getDecidedBy(), "PLAN_EXECUTING", p.getId().toString());
        return p;
    }

    @Transactional
    public PlannedAction finish(UUID investigationId, UUID actionId, List<UUID> evidenceIds, String error) {
        PlannedAction p = actions.findForUpdate(actionId)
                .orElseThrow(() -> new IllegalArgumentException("action not found"));
        if (!investigationId.equals(p.getInvestigationId()) || !"EXECUTING".equals(p.getStatus())) {
            throw new IllegalStateException("action is not executing in this investigation");
        }
        p.setStatus(error == null ? "EXECUTED" : "FAILED");
        p.setResultEvidenceIds(evidenceIds.toArray(new UUID[0]));
        p.setError(error == null ? null : error.substring(0, Math.min(2000, error.length())));
        actions.save(p);
        journal.appendQuiet(investigationId, p.getDecidedBy(), "PLAN_" + p.getStatus(),
                p.getKind() + " " + p.getId() + (error == null ? " -> " + evidenceIds.size() + " evidence rows" : " :: " + p.getError()));
        return p;
    }
}
