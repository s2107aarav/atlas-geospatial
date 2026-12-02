package com.military.intelligence.service;

import com.military.intelligence.domain.Evidence;
import com.military.intelligence.repository.EvidenceRepository;
import com.military.intelligence.repository.InvestigationRepository;
import com.military.intelligence.service.collector.DocumentCollector;
import com.military.intelligence.service.collector.ObservationCollector;
import com.military.intelligence.service.collector.StructuredCollector;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Item 4: single doorway for lawful intake; collectors build, this persists. */
@Service
public class IntakeService {

    private final EvidenceRepository evidence;
    private final InvestigationRepository investigations;
    private final DocumentCollector documents;
    private final StructuredCollector structured;
    private final ObservationCollector observations;
    private final RlsService rls;

    public IntakeService(EvidenceRepository evidence, InvestigationRepository investigations,
                         DocumentCollector documents, StructuredCollector structured,
                         ObservationCollector observations, RlsService rls) {
        this.evidence = evidence;
        this.investigations = investigations;
        this.documents = documents;
        this.structured = structured;
        this.observations = observations;
        this.rls = rls;
    }

    private UUID requireInvestigation(UUID id) {
        if (id != null && !investigations.existsById(id)) {
            throw new IllegalArgumentException("investigation not found");
        }
        return id;
    }

    @Transactional
    public Evidence intakeDocument(UUID investigationId, Map<String, Object> input) {
        Map<String, Object> in = new HashMap<>(input);
        return saveWithProvenance(documents.collect(requireInvestigation(investigationId), in), in);
    }

    public Evidence intakeStructured(UUID investigationId, MultipartFile file, String publisher) {
        requireInvestigation(investigationId);
        Map<String, Object> in = new HashMap<>();
        in.put("file", file);
        if (publisher != null) in.put("publisher", publisher);
        Evidence e = structured.collect(investigationId, in);
        return evidence.save(e);
    }

    @Transactional
    public Evidence intakeObservation(UUID investigationId, Map<String, Object> input) {
        Map<String, Object> in = new HashMap<>(input);
        Evidence e = observations.collect(requireInvestigation(investigationId), in);
        return evidence.save(e);
    }

    private Evidence saveWithProvenance(Evidence row, Map<String, Object> input) {
        Object synthetic = input.get("synthetic");
        if (input.containsKey("synthetic") && !(synthetic instanceof Boolean)) {
            throw new IllegalArgumentException("synthetic must be a boolean when supplied");
        }
        if (Boolean.TRUE.equals(synthetic)) {
            row.setSynthetic(true);
            row.setProvenanceClass("SYNTHETIC");
            return rls.asTraining(() -> evidence.saveAndFlush(row));
        }
        return evidence.save(row);
    }

}
