package com.military.intelligence.repository;

import com.military.intelligence.domain.AchCell;
import com.military.intelligence.domain.AchCell.AchCellId;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface AchCellRepository extends JpaRepository<AchCell, AchCellId> {
    List<AchCell> findByHypothesisId(UUID hypothesisId);
    List<AchCell> findByEvidenceId(UUID evidenceId);
}
