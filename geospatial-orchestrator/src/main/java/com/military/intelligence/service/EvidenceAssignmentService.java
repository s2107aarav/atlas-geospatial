package com.military.intelligence.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.military.intelligence.domain.Evidence;
import com.military.intelligence.repository.EvidenceRepository;
import com.military.intelligence.repository.InvestigationRepository;
import jakarta.persistence.EntityManager;
import org.springframework.beans.BeanUtils;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

@Service
public class EvidenceAssignmentService {
    private final EvidenceRepository evidence;
    private final InvestigationRepository investigations;
    private final EntityManager entityManager;
    private final ObjectMapper mapper;

    public EvidenceAssignmentService(EvidenceRepository evidence, InvestigationRepository investigations,
                                     EntityManager entityManager, ObjectMapper mapper) {
        this.evidence = evidence;
        this.investigations = investigations;
        this.entityManager = entityManager;
        this.mapper = mapper;
    }

    @Transactional
    public Evidence assign(UUID sourceId, UUID investigationId) {
        Evidence source = evidence.findById(sourceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Evidence not found"));
        if (!investigations.existsById(investigationId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Investigation not found");
        }
        if (investigationId.equals(source.getInvestigationId())) {
            return source;
        }
        if (source.getInvestigationId() != null || Boolean.TRUE.equals(source.getSynthetic())
                || source.getChainHash() == null || source.getSha256() == null) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Only committed inbox evidence can be filed");
        }

        String key = "evidence-assignment:" + sourceId + ":" + investigationId;
        UUID filedId = UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
        entityManager.createNativeQuery("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(:key, 0))")
                .setParameter("key", key).getSingleResult();
        return evidence.findById(filedId).orElseGet(() -> {
            Evidence filed = new Evidence();
            BeanUtils.copyProperties(source, filed, "id", "investigationId", "createdAt",
                    "priorHash", "chainHash", "chainSequence", "chainVersion", "provenanceClass", "transformChain");
            filed.setId(filedId);
            filed.setInvestigationId(investigationId);
            filed.setCreatedAt(Timestamp.from(Instant.now()));
            filed.setProvenanceClass("UNVERIFIED");
            filed.setTransformChain(assignedLineage(source));
            return evidence.saveAndFlush(filed);
        });
    }

    private String assignedLineage(Evidence source) {
        try {
            var lineage = mapper.createArrayNode();
            if (source.getTransformChain() != null) {
                var original = mapper.readTree(source.getTransformChain());
                if (original.isArray()) original.forEach(lineage::add);
                else lineage.add(original);
            }
            lineage.addObject().put("action", "FILED_FROM_INBOX")
                    .put("sourceEvidenceId", source.getId().toString())
                    .put("sourceChainHash", source.getChainHash());
            return mapper.writeValueAsString(lineage);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Invalid stored evidence lineage", e);
        }
    }
}
