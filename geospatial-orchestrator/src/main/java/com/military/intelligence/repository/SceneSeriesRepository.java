package com.military.intelligence.repository;

import com.military.intelligence.domain.SceneSeries;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface SceneSeriesRepository extends JpaRepository<SceneSeries, UUID> {
    List<SceneSeries> findByTileKeyOrderByT2Desc(String tileKey);
    List<SceneSeries> findByDriftGreaterThanEqualOrderByDriftDesc(float minDrift);
}
