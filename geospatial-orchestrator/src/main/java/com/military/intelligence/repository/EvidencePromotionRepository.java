package com.military.intelligence.repository;

import com.military.intelligence.domain.EvidencePromotion;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.UUID;

public interface EvidencePromotionRepository extends JpaRepository<EvidencePromotion, UUID> {
}
