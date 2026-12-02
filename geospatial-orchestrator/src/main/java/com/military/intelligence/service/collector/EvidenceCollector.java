package com.military.intelligence.service.collector;

import com.military.intelligence.domain.Evidence;

import java.util.Map;
import java.util.UUID;

/**
 * one abstraction for every lawful public-source collector.
 * Each collector returns an unsaved Evidence row; IntakeService persists it.
 * Future collectors (news, FIRMS pull, AIS, STAC) implement this interface —
 * no controller changes needed. Collectors must never touch private sources,
 * credentials, or access-controlled endpoints.
 */
public interface EvidenceCollector {

    /** Stable method name, e.g. DOCUMENT_INTAKE, STRUCTURED_INTAKE, URL_FETCH. */
    String ingestMethod();

    /**
     * @param investigationId owning investigation (nullable = unassigned inbox)
     * @param input collector-specific input (text fields, bytes, URL)
     */
    Evidence collect(UUID investigationId, Map<String, Object> input);
}
