package com.military.intelligence.service;

import com.military.intelligence.domain.Requirement;
import com.military.intelligence.repository.RequirementRepository;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** PIRs: analyst-created, analyst-advanced. The system reports counts; it never grades. */
@Service
public class RequirementService {

    public static final Set<String> STATUSES = Set.of("OPEN", "PARTIAL", "ANSWERED", "CONTRADICTED");

    private final RequirementRepository repo;

    public RequirementService(RequirementRepository repo) {
        this.repo = repo;
    }

    public Requirement create(UUID investigationId, String code, String question, String analyst) {
        if (code == null || code.isBlank() || question == null || question.isBlank()) {
            throw new IllegalArgumentException("Requirement code and question are required");
        }
        Requirement r = new Requirement();
        r.setId(UUID.randomUUID());
        r.setInvestigationId(investigationId);
        r.setCode(code.trim().toUpperCase());
        r.setQuestion(question.trim());
        r.setStatus("OPEN");
        r.setAnalyst(analyst);
        r.setCreatedAt(new Timestamp(System.currentTimeMillis()));
        return repo.save(r);
    }

    public Requirement setStatus(UUID id, String status, String analyst) {
        Requirement r = repo.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("requirement not found"));
        if (!STATUSES.contains(status)) {
            throw new IllegalArgumentException("Invalid requirement status: " + status);
        }
        r.setStatus(status);
        r.setAnalyst(analyst);
        return repo.save(r);
    }

    public List<Requirement> list(UUID investigationId) {
        return repo.findByInvestigationIdOrderByCodeAsc(investigationId);
    }
}
