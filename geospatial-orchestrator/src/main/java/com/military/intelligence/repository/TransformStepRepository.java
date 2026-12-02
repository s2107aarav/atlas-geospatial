package com.military.intelligence.repository;

import com.military.intelligence.domain.TransformStep;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface TransformStepRepository extends JpaRepository<TransformStep, UUID> {
    List<TransformStep> findByTaskIdOrderByCreatedAtAsc(UUID taskId);
}
