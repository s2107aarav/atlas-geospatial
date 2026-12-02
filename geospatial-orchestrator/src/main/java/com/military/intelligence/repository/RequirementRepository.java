package com.military.intelligence.repository;

import com.military.intelligence.domain.Requirement;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface RequirementRepository extends JpaRepository<Requirement, UUID> {
    List<Requirement> findByInvestigationIdOrderByCodeAsc(UUID investigationId);
}
