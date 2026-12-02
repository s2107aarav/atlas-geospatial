package com.military.intelligence.repository;

import com.military.intelligence.domain.AssessmentClaim;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface AssessmentClaimRepository extends JpaRepository<AssessmentClaim, UUID> {
    List<AssessmentClaim> findByInvestigationId(UUID investigationId);
}
