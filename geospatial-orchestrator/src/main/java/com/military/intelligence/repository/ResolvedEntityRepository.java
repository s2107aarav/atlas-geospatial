package com.military.intelligence.repository;

import com.military.intelligence.domain.ResolvedEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface ResolvedEntityRepository extends JpaRepository<ResolvedEntity, UUID> {
    List<ResolvedEntity> findByInvestigationId(UUID investigationId);
}
