package com.military.intelligence.controller;

import com.military.intelligence.domain.AssessmentClaim;
import com.military.intelligence.domain.StatementTag;
import com.military.intelligence.repository.AssessmentClaimRepository;
import com.military.intelligence.repository.InvestigationRepository;
import com.military.intelligence.service.StatementValidator;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/intelligence/investigations/{iid}/claims")
public class AssessmentClaimController {

    private final AssessmentClaimRepository repo;
    private final InvestigationRepository investigations;
    private final StatementValidator validator;

    public AssessmentClaimController(AssessmentClaimRepository repo, InvestigationRepository investigations,
                                     StatementValidator validator) {
        this.repo = repo;
        this.investigations = investigations;
        this.validator = validator;
    }

    public record ClaimRequest(String text, List<UUID> evidenceIds, String status) {}

    @PostMapping
    @Transactional
    public AssessmentClaim createClaim(@PathVariable UUID iid, @RequestBody ClaimRequest request) {
        requireInvestigation(iid);
        String status = request.status() == null ? "UNVERIFIED" : request.status();
        if (!Set.of("SUPPORTED", "UNVERIFIED", "STRUCK").contains(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown assessment claim status");
        }
        List<UUID> ids = request.evidenceIds() == null ? List.of() : request.evidenceIds();
        if (ids.stream().anyMatch(java.util.Objects::isNull) || new HashSet<>(ids).size() != ids.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Evidence ids must be non-null and distinct");
        }
        StatementTag tag = "SUPPORTED".equals(status) ? StatementTag.SOURCE_FACT : StatementTag.ANALYST_ASSESSMENT;
        try {
            var grounded = validator.validateGrounded(iid, new StatementValidator.CheckedStatement(
                    tag, request.text(), ids, null));
            if (grounded.tiers().values().stream().anyMatch(tier -> !"REAL".equals(tier))) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Claims can cite only REAL evidence");
            }
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        } catch (IllegalStateException e) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage(), e);
        }
        AssessmentClaim claim = new AssessmentClaim();
        claim.setId(UUID.randomUUID());
        claim.setInvestigationId(iid);
        claim.setText(request.text().strip());
        claim.setEvidenceIds(ids);
        claim.setStatus(status);
        claim.setCreatedAt(Timestamp.from(Instant.now()));
        return repo.save(claim);
    }

    @GetMapping
    public List<AssessmentClaim> getClaims(@PathVariable UUID iid) {
        requireInvestigation(iid);
        return repo.findByInvestigationId(iid);
    }

    private void requireInvestigation(UUID iid) {
        if (!investigations.existsById(iid)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Investigation not found");
        }
    }
}
