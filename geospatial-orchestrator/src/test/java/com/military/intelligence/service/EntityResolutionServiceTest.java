package com.military.intelligence.service;

import com.military.intelligence.domain.ResolvedEntity;
import com.military.intelligence.repository.ResolvedEntityRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;

class EntityResolutionServiceTest {

    private EntityResolutionService service(ResolvedEntityRepository repo) {
        var s = new EntityResolutionService(repo);
        EntityManager em = Mockito.mock(EntityManager.class, Mockito.RETURNS_DEEP_STUBS);
        ReflectionTestUtils.setField(s, "entityManager", em);
        return s;
    }
    private ResolvedEntity stored(String name, String... aliases) {
        ResolvedEntity e = new ResolvedEntity();
        e.setId(UUID.randomUUID());
        e.setKind("FACILITY");
        e.setCanonicalName(name);
        e.setAliases(new java.util.HashSet<>(Set.of(aliases)));
        return e;
    }

    @Test
    void personKindRejected() {
        var repo = Mockito.mock(ResolvedEntityRepository.class);
        assertThrows(IllegalArgumentException.class, () -> service(repo)
                .create(UUID.randomUUID(), "PERSON", "Someone", Set.of(), null, null));
    }

    @Test
    void gradesExactAliasSubstringAndMiss() {
        var repo = Mockito.mock(ResolvedEntityRepository.class);
        var s = service(repo);
        var e = stored("Solvane Aggregate Quarry", "Solvane Quarry");

        assertEquals("CONFIRMED", s.grade("solvane aggregate quarry?", e).resolution());
        assertEquals("CONFIRMED", s.grade("Solvane Quarry", e).resolution());
        assertEquals("POSSIBLE", s.grade("Solvane", e).resolution());
        assertEquals("UNRESOLVED", s.grade("Rotterdam Terminal", e).resolution());
    }

    @Test
    void mergeMovesAliasesAndLinksWithReason() {
        var repo = Mockito.mock(ResolvedEntityRepository.class);
        var keep = stored("Solvane Aggregate Quarry");
        var drop = stored("Solvane Quarry Site", "Old Pit");
        Mockito.when(repo.findById(keep.getId())).thenReturn(Optional.of(keep));
        Mockito.when(repo.findById(drop.getId())).thenReturn(Optional.of(drop));
        Mockito.when(repo.save(any())).thenAnswer(i -> i.getArgument(0));

        var merged = service(repo).merge(keep.getId(), drop.getId(), "analyst-1", "same operator filing");
        assertTrue(merged.getAliases().contains("Solvane Quarry Site"));
        assertTrue(merged.getAliases().contains("Old Pit"));
        assertEquals(keep.getId(), drop.getMergedInto());
    }

    @Test
    void mergeRequiresReasonAndDistinctIds() {
        var repo = Mockito.mock(ResolvedEntityRepository.class);
        var e = stored("X");
        Mockito.when(repo.findById(any())).thenReturn(Optional.of(e));
        var s = service(repo);
        assertThrows(IllegalArgumentException.class,
                () -> s.merge(e.getId(), e.getId(), "a", "r"));
        assertThrows(IllegalArgumentException.class,
                () -> s.merge(e.getId(), UUID.randomUUID(), "a", "  "));
    }

    @Test
    void mergeJournalsBothKinds() {
        var repo = Mockito.mock(ResolvedEntityRepository.class);
        var keep = stored("Quarry");
        keep.setKind("FACILITY");
        var drop = stored("Buffer edge");
        drop.setKind("LOCATION");
        Mockito.when(repo.findById(keep.getId())).thenReturn(Optional.of(keep));
        Mockito.when(repo.findById(drop.getId())).thenReturn(Optional.of(drop));
        Mockito.when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        var journal = Mockito.mock(JournalService.class);
        var em = Mockito.mock(EntityManager.class, Mockito.RETURNS_DEEP_STUBS);
        var s = new EntityResolutionService(repo, journal);
        ReflectionTestUtils.setField(s, "entityManager", em);
        s.merge(keep.getId(), drop.getId(), "red-team", "testing cross-kind");
        var captor = ArgumentCaptor.forClass(String.class);
        Mockito.verify(journal).appendQuiet(
                Mockito.eq(keep.getInvestigationId()),
                Mockito.eq("red-team"),
                Mockito.eq("ENTITY_MERGE"),
                captor.capture());
        assertTrue(captor.getValue().contains("LOCATION"));
        assertTrue(captor.getValue().contains("FACILITY"));
    }
}
