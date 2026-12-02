package com.military.intelligence.repository;

import com.military.intelligence.domain.GroundingAudit;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface GroundingAuditRepository extends JpaRepository<GroundingAudit, UUID> {
    List<GroundingAudit> findByInvestigationId(UUID investigationId);
}
