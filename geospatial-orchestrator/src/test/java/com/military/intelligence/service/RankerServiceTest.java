package com.military.intelligence.service;

import com.military.intelligence.domain.SearchResult;
import com.military.intelligence.repository.RankerVersionRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class RankerServiceTest {

    private SearchResult hit(String name, double vit, float ndvi, float ndwi, float bright) {
        return new SearchResult(name, 0, 0, vit, "Forest", ndvi, ndwi, bright,
                vit, 0.8, 0.5, 0.5, vit, null);
    }

    private RankerService svc() {
        RankerVersionRepository repo = Mockito.mock(RankerVersionRepository.class);
        Mockito.when(repo.findById(Mockito.any())).thenReturn(Optional.empty());
        return new RankerService(repo);
    }

    @Test
    void basePreservesHybridWeightsByDefault() {
        var s = svc().rerank(List.of(hit("a", 0.9f, 0.6f, 0.1f, 3000f)), 0.6, 0.1, 3000, null);
        assertEquals(1, s.size());
        // 0.7*0.9 + 0.15*0.8 + 0.1*0.5 + 0.05*0.5 = 0.825, no penalties
        assertEquals(0.825, s.get(0).score(), 1e-4);
        assertTrue(s.get(0).terms().containsKey("water_mismatch"));
    }

    @Test
    void corruptNdviVetoes() {
        var s = svc().rerank(List.of(hit("a", 0.95f, 5.0f, 0.1f, 3000f)), 0.6, 0.1, 3000, null);
        assertEquals(0.0, s.get(0).score());
    }

    @Test
    void waterMismatchDemotes() {
        var wet = hit("wet", 0.9f, 0.6f, -0.5f, 3000f);
        var dry = hit("dry", 0.9f, 0.6f, 0.5f, 3000f);
        var s = svc().rerank(List.of(wet, dry), 0.6, 0.5, 3000, null);
        assertEquals("dry", s.get(0).result().getFilename());
        assertEquals(-0.25, s.get(1).terms().get("water_mismatch"), 1e-9);
    }

    @Test
    void malformedWeightRowFallsBack() {
        RankerVersionRepository repo = Mockito.mock(RankerVersionRepository.class);
        var row = new com.military.intelligence.domain.RankerVersion();
        row.setVersion("hybrid/1");
        row.setWeights("not json{{");
        Mockito.when(repo.findById("hybrid/1")).thenReturn(Optional.of(row));
        var s = new RankerService(repo)
                .rerank(List.of(hit("a", 0.9f, 0.6f, 0.1f, 3000f)), 0.6, 0.1, 3000, "hybrid/1");
        assertEquals(0.825, s.get(0).score(), 1e-4);
    }
}
