package com.military.intelligence.repository;

import com.military.intelligence.domain.CopilotOutput;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface CopilotOutputRepository extends JpaRepository<CopilotOutput, UUID> {
    List<CopilotOutput> findByInvestigationIdOrderByCreatedAtDesc(UUID investigationId);
}
