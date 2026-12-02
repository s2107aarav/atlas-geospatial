package com.military.intelligence.repository;

import com.military.intelligence.domain.StandingWatch;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface StandingWatchRepository extends JpaRepository<StandingWatch, UUID> {
    List<StandingWatch> findByActiveTrue();
}
