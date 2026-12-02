package com.military.intelligence.repository;

import com.military.intelligence.domain.JournalEntry;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface JournalEntryRepository extends JpaRepository<JournalEntry, UUID> {
    List<JournalEntry> findByInvestigationIdOrderByCreatedAtAscIdAsc(UUID investigationId);
}
