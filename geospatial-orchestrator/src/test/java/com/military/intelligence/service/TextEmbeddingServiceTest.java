package com.military.intelligence.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.military.intelligence.domain.Evidence;
import com.military.intelligence.repository.EvidenceRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;

class TextEmbeddingServiceTest {

    static class FakeEmbed extends TextEmbeddingService {
        FakeEmbed(EvidenceRepository evidence, ObjectMapper mapper) {
            super(evidence, mapper);
        }

        @Override
        protected List<List<Double>> embedViaHttp(List<String> texts) {
            return texts.stream().map(t -> IntStream.range(0, 384)
                    .mapToObj(i -> 0.01).collect(Collectors.toList())).toList();
        }
    }

    private FakeEmbed service(Evidence e) {
        EvidenceRepository repo = Mockito.mock(EvidenceRepository.class);
        Mockito.when(repo.findById(any())).thenReturn(Optional.ofNullable(e));
        var s = new FakeEmbed(repo, new ObjectMapper());
        EntityManager em = Mockito.mock(EntityManager.class, Mockito.RETURNS_DEEP_STUBS);
        ReflectionTestUtils.setField(s, "entityManager", em);
        return s;
    }

    private Evidence doc(String text) {
        Evidence e = new Evidence();
        e.setId(UUID.randomUUID());
        e.setSourceType("DOCUMENT");
        e.setIngestMethod("DOCUMENT_INTAKE");
        e.setAnalystNote(text);
        return e;
    }

    @Test
    void chunkingMirrorsPython() {
        assertEquals(List.of(), TextEmbeddingService.chunk(null));
        assertEquals(List.of(), TextEmbeddingService.chunk("  "));
        assertEquals(3, TextEmbeddingService.chunk("x".repeat(4000)).size());
        assertEquals(8, TextEmbeddingService.chunk("y".repeat(20000)).size());
        assertEquals("[1.0,2.5]", TextEmbeddingService.toVectorLiteral(List.of(1.0, 2.5)));
    }

    @Test
    void embedsAndReplacesChunks() throws Exception {
        var s = service(doc("Some report text here"));
        assertEquals(1, s.embedEvidence(UUID.randomUUID()));
    }

    @Test
    void blankTextRejected() {
        var s = service(doc("   "));
        assertThrows(IllegalArgumentException.class, () -> s.embedEvidence(UUID.randomUUID()));
    }

    @Test
    void missingEvidenceRejected() {
        EvidenceRepository repo = Mockito.mock(EvidenceRepository.class);
        Mockito.when(repo.findById(any())).thenReturn(Optional.empty());
        var s = new FakeEmbed(repo, new ObjectMapper());
        EntityManager em = Mockito.mock(EntityManager.class, Mockito.RETURNS_DEEP_STUBS);
        ReflectionTestUtils.setField(s, "entityManager", em);
        assertThrows(IllegalArgumentException.class, () -> s.embedEvidence(UUID.randomUUID()));
    }
}
