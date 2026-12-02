package com.military.intelligence.repository;

import com.military.intelligence.domain.TimelineEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface TimelineEventRepository extends JpaRepository<TimelineEvent, UUID> {
    List<TimelineEvent> findByInvestigationIdOrderByObservedAtAsc(UUID investigationId);
}
