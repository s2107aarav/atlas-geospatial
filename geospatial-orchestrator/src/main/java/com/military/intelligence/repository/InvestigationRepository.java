package com.military.intelligence.repository;

import com.military.intelligence.domain.Investigation;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.UUID;

public interface InvestigationRepository extends JpaRepository<Investigation, UUID> {
}
