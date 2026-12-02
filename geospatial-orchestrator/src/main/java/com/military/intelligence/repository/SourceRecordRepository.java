package com.military.intelligence.repository;

import com.military.intelligence.domain.SourceRecord;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SourceRecordRepository extends JpaRepository<SourceRecord, String> {
}
