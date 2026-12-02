package com.military.intelligence.service;

import com.military.intelligence.repository.CollectionGapRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;

class GapServiceTest {

    private GapService service() {
        var repo = Mockito.mock(CollectionGapRepository.class);
        Mockito.when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        var s = new GapService(repo);
        EntityManager em = Mockito.mock(EntityManager.class, Mockito.RETURNS_DEEP_STUBS);
        jakarta.persistence.Query q = Mockito.mock(jakarta.persistence.Query.class);
        Mockito.when(em.createNativeQuery(anyString())).thenReturn(q);
        Mockito.when(q.setParameter(anyString(), any())).thenReturn(q);
        Mockito.when(q.getResultList()).thenReturn(List.of());
        ReflectionTestUtils.setField(s, "entityManager", em);
        return s;
    }

    @Test
    void createRequiresDescription() {
        var s = service();
        assertThrows(IllegalArgumentException.class,
                () -> s.create(UUID.randomUUID(), "  ", null, null, null));
        var g = s.create(UUID.randomUUID(), "No post-June imagery", "SATELLITE_OPTICAL", "after June", "buffer polygon");
        assertEquals("OPEN", g.getStatus());
        assertNotNull(g.getId());
    }

    @Test
    void suggestionsCombineCoverageHoles() {
        var s = service();
        var out = s.suggest(UUID.randomUUID());
        assertNotNull(out);
    }
}
