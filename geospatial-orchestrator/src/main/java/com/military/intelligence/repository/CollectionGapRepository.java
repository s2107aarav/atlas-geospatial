package com.military.intelligence.repository;

import com.military.intelligence.domain.CollectionGap;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface CollectionGapRepository extends JpaRepository<CollectionGap, UUID> {
    List<CollectionGap> findByInvestigationId(UUID investigationId);
}
