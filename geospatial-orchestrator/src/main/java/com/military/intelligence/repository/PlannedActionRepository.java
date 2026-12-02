package com.military.intelligence.repository;

import com.military.intelligence.domain.PlannedAction;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface PlannedActionRepository extends JpaRepository<PlannedAction, UUID> {
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select p from PlannedAction p where p.id = :id")
    java.util.Optional<PlannedAction> findForUpdate(@org.springframework.data.repository.query.Param("id") UUID id);

    List<PlannedAction> findByInvestigationIdOrderByCreatedAtDesc(UUID investigationId);
}
