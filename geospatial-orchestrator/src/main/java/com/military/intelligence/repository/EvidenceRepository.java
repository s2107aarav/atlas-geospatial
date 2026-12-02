package com.military.intelligence.repository;

import com.military.intelligence.domain.Evidence;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface EvidenceRepository extends JpaRepository<Evidence, UUID> {
    org.springframework.data.domain.Page<Evidence> findByInvestigationId(
            UUID investigationId, org.springframework.data.domain.Pageable pageable);
    List<Evidence> findByTaskId(UUID taskId);
    List<Evidence> findByInvestigationId(UUID investigationId);
}
