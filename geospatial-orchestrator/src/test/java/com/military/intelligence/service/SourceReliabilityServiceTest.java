package com.military.intelligence.service;

import com.military.intelligence.domain.SourceRecord;
import com.military.intelligence.repository.SourceRecordRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SourceReliabilityServiceTest {

    private SourceReliabilityService service(EntityManager em) throws Exception {
        SourceReliabilityService svc = new SourceReliabilityService(
                Mockito.mock(SourceRecordRepository.class));
        Field f = SourceReliabilityService.class.getDeclaredField("entityManager");
        f.setAccessible(true);
        f.set(svc, em);
        return svc;
    }

    @Test
    void gradeValidation() {
        SourceRecordRepository repo = Mockito.mock(SourceRecordRepository.class);
        SourceRecord rec = new SourceRecord();
        rec.setName("GDELT");
        Mockito.when(repo.findById("GDELT")).thenReturn(Optional.of(rec));
        Mockito.when(repo.save(Mockito.any())).thenAnswer(i -> i.getArgument(0));
        SourceReliabilityService svc = new SourceReliabilityService(repo);

        var graded = svc.grade("GDELT", "b", "analyst-1", "track record reviewed, noisy geocoding");
        assertEquals("B", graded.getReliability());
        assertEquals("analyst-1", graded.getReliabilitySetBy());
        assertNotNull(graded.getReliabilitySetAt());

        assertThrows(IllegalArgumentException.class,
                () -> svc.grade("GDELT", "Z", "analyst-1", "long enough reason here"));
        assertThrows(IllegalArgumentException.class,
                () -> svc.grade("GDELT", "A", "analyst-1", "short"));
        assertThrows(IllegalArgumentException.class,
                () -> svc.grade("GDELT", "A", "  ", "long enough reason here"));
        assertThrows(IllegalArgumentException.class,
                () -> svc.grade("NOPE", "A", "analyst-1", "long enough reason here"));
    }

    @Test
    void ceilingMapping() {
        assertEquals("HIGH", SourceReliabilityService.capForGrade("A"));
        assertEquals("HIGH", SourceReliabilityService.capForGrade("B"));
        assertEquals("MODERATE", SourceReliabilityService.capForGrade("C"));
        assertEquals("LOW", SourceReliabilityService.capForGrade("D"));
        assertEquals("LOW", SourceReliabilityService.capForGrade("F"));
        assertEquals("LOW", SourceReliabilityService.capForGrade(null));

        var ok = SourceReliabilityService.ceiling("P", "B",
                new SourceReliabilityService.TrackRecord(5, 2, 0));
        assertEquals("HIGH", ok.ceiling());

        var bad = SourceReliabilityService.ceiling("P", "A",
                new SourceReliabilityService.TrackRecord(5, 1, 2));
        assertEquals("LOW", bad.ceiling());
        assertTrue(String.join(" ", bad.reasons()).contains("contradicted 2 > corroborated 1"));

        var fresh = SourceReliabilityService.ceiling("P", null,
                new SourceReliabilityService.TrackRecord(0, 0, 0));
        assertEquals("LOW", fresh.ceiling());
    }

    private EntityManager emReturning(List<?>... results) {
        EntityManager em = Mockito.mock(EntityManager.class);
        Query q = Mockito.mock(Query.class);
        Mockito.when(em.createNativeQuery(Mockito.anyString())).thenReturn(q);
        Mockito.when(q.setParameter(Mockito.anyString(), Mockito.any())).thenReturn(q);
        var queue = new java.util.LinkedList<List<?>>(java.util.Arrays.asList(results));
        Mockito.when(q.getResultList()).thenAnswer(i -> queue.poll());
        return em;
    }

    @Test
    void trackRecordsFromStoredRows() throws Exception {
        UUID h1 = UUID.randomUUID(), h2 = UUID.randomUUID();
        EntityManager em = emReturning(
                List.of(new Object[]{"Watch", 3L}, new Object[]{"Operator", 1L}),
                List.of(new Object[]{"Watch", h1}, new Object[]{"Operator", h1},
                        new Object[]{"Watch", h2}),
                List.of("Operator"));
        var tracks = service(em).trackRecords(UUID.randomUUID());
        assertEquals(3, tracks.get("Watch").used());
        assertEquals(1, tracks.get("Watch").corroborated()); // h1 has 2 supporters
        assertEquals(0, tracks.get("Watch").contradicted());
        assertEquals(1, tracks.get("Operator").contradicted());
        assertEquals(1, tracks.get("Operator").corroborated()); // h1
    }

    @Test
    void ledgerRollupTakesWeakest() throws Exception {
        UUID h1 = UUID.randomUUID();
        EntityManager em = emReturning(
                java.util.Collections.singletonList(new Object[]{"Watch", 2L}),
                java.util.Collections.singletonList(new Object[]{"Watch", h1}),
                List.of());
        var ledger = service(em).ledger(UUID.randomUUID());
        assertEquals("LOW", ledger.get("caseCeiling")); // ungraded publisher
        assertEquals(1, ((List<?>) ledger.get("publishers")).size());
    }
}
