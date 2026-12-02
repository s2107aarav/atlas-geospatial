package com.military.intelligence.repository;

import com.military.intelligence.domain.StacScene;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface StacSceneRepository extends JpaRepository<StacScene, UUID> {
    List<StacScene> findByInvestigationIdOrderByAcquiredAtDesc(UUID investigationId);
    Optional<StacScene> findByInvestigationIdAndCollectionAndItemId(UUID investigationId, String collection, String itemId);
}
