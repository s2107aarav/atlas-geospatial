package com.military.intelligence.service;

import com.military.intelligence.domain.GroundingAudit;
import com.military.intelligence.repository.GroundingAuditRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class GroundingAuditWriter {
    private final GroundingAuditRepository audits;
    public GroundingAuditWriter(GroundingAuditRepository audits) { this.audits = audits; }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void persist(GroundingAudit row) { audits.saveAndFlush(row); }
}
