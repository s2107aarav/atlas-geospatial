package com.military.intelligence.repository;

import com.military.intelligence.domain.RelevanceVerdict;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.UUID;

public interface RelevanceVerdictRepository extends JpaRepository<RelevanceVerdict, UUID> {
}
