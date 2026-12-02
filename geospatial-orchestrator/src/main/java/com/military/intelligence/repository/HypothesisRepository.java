package com.military.intelligence.repository;

import com.military.intelligence.domain.Hypothesis;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface HypothesisRepository extends JpaRepository<Hypothesis, UUID> {
    List<Hypothesis> findByInvestigationId(UUID investigationId);
}
