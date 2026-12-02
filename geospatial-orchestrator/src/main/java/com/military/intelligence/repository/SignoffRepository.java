package com.military.intelligence.repository;

import com.military.intelligence.domain.Signoff;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface SignoffRepository extends JpaRepository<Signoff, UUID> {
    List<Signoff> findByInvestigationIdOrderByCreatedAtDesc(UUID investigationId);
}
