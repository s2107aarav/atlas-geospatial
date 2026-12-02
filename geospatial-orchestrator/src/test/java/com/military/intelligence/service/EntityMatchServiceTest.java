package com.military.intelligence.service;

import com.military.intelligence.domain.ResolvedEntity;
import com.military.intelligence.repository.ResolvedEntityRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.lang.reflect.Field;
import java.sql.Timestamp;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class EntityMatchServiceTest {

    private static final long DAY = 86_400_000L;

    private EntityMatchService.EntityContext ctx(String kind, Set<String> names,
                                                 double[][] coords, long[] instants,
                                                 String... pubs) {
        Set<UUID> ev = new HashSet<>();
        // random evidence ids: sharing must be explicit, never accidental
        for (int i = 0; i < Math.max(1, names.size()); i++) ev.add(UUID.randomUUID());
        return new EntityMatchService.EntityContext(
                UUID.randomUUID(), kind, new HashSet<>(names), ev,
                new HashSet<>(List.of(pubs)),
                new HashSet<>(),
                java.util.Arrays.stream(coords).map(c -> new double[]{c[0], c[1]}).toList(),
                java.util.Arrays.stream(instants).boxed().toList());
    }

    private EntityMatchService service() {
        return new EntityMatchService(Mockito.mock(ResolvedEntityRepository.class));
    }

    @Test
    void typoNearbyAndOverlappingIsProbable() {
        var a = ctx("FACILITY", Set.of("Solvane Aggregate Quarry"),
                new double[][]{{52.5, 13.4}}, new long[]{1_714_000_000_000L}, "River Watch");
        var b = ctx("FACILITY", Set.of("Solvane Agregate Quarry"),
                new double[][]{{52.51, 13.41}}, new long[]{1_714_000_100_000L}, "River Watch");
        var r = service().score(a, b);
        assertEquals("PROBABLE", r.resolution(), r.reasons().toString());
        assertTrue(((Number) r.breakdown().get("nameSim")).doubleValue() >= 0.7);
        assertTrue(r.reasons().toString().contains("distance"));
    }

    @Test
    void exactAliasPlusSharedEvidenceIsConfirmed() {
        var a = ctx("FACILITY", Set.of("Solvane Aggregate Quarry", "Solvane Quarry"),
                new double[][]{}, new long[]{}, "A");
        // force shared evidence by reusing a's evidence ids
        var b = new EntityMatchService.EntityContext(UUID.randomUUID(), "FACILITY",
                Set.of("Solvane Quarry"), a.evidenceIds(), Set.of("B"),
                new HashSet<>(), List.of(), List.of());
        var r = service().score(a, b);
        assertEquals("CONFIRMED", r.resolution(), r.reasons().toString());
    }

    @Test
    void exactNameFarApartDisjointTimeIsProbableNamesake() {
        var a = ctx("FACILITY", Set.of("Harbor Terminal"),
                new double[][]{{52.5, 13.4}}, new long[]{1_714_000_000_000L}, "A");
        var b = ctx("FACILITY", Set.of("Harbor Terminal"),
                new double[][]{{19.0, -155.0}}, new long[]{1_714_000_000_000L + 60 * DAY}, "B");
        var r = service().score(a, b);
        // exact names are never REJECTED; contradiction downgrades to PROBABLE
        assertEquals("PROBABLE", r.resolution(), r.reasons().toString());
        assertTrue(String.join(" ", r.reasons()).contains("namesake"));
    }

    @Test
    void similarNameFarApartDisjointTimeIsRejected() {
        var a = ctx("FACILITY", Set.of("Harbor Terminal"),
                new double[][]{{52.5, 13.4}}, new long[]{1_714_000_000_000L}, "A");
        var b = ctx("FACILITY", Set.of("Harbor Depot"),
                new double[][]{{19.0, -155.0}}, new long[]{1_714_000_000_000L + 60 * DAY}, "B");
        var r = service().score(a, b);
        assertEquals("REJECTED", r.resolution(), r.reasons().toString());
    }

    @Test
    void unrelatedNamesNoSignalsUnresolved() {
        var a = ctx("ORGANIZATION", Set.of("River Watch Alliance"),
                new double[][]{}, new long[]{}, "A");
        var b = ctx("ORGANIZATION", Set.of("Baltic Freight Consortium"),
                new double[][]{}, new long[]{}, "B");
        var r = service().score(a, b);
        // no data either way: honestly unknown, not rejected
        assertEquals("UNRESOLVED", r.resolution(), r.reasons().toString());
    }

    @Test
    void ambiguousStaysUnresolved() {
        var a = ctx("FACILITY", Set.of("North Depot"),
                new double[][]{}, new long[]{}, "A");
        var b = ctx("FACILITY", Set.of("Northern Depot Yard"),
                new double[][]{}, new long[]{}, "B");
        var r = service().score(a, b);
        assertTrue(Set.of("POSSIBLE", "UNRESOLVED").contains(r.resolution()), r.resolution());
        assertNotEquals("CONFIRMED", r.resolution());
    }

    @Test
    void reasonsAlwaysCarryNumbers() {
        var a = ctx("VESSEL", Set.of("Baltic Carrier"),
                new double[][]{{59.9, 30.2}}, new long[]{1_714_000_000_000L}, "A");
        var b = ctx("VESSEL", Set.of("Baltic Carrier II"),
                new double[][]{{59.91, 30.21}}, new long[]{1_714_000_050_000L}, "A");
        var r = service().score(a, b);
        String joined = String.join(" | ", r.reasons());
        assertTrue(joined.contains("name similarity = "));
        assertTrue(joined.contains("distance = "));
        assertTrue(r.breakdown().containsKey("sharedEvidence"));
    }

    @Test
    void candidatesNeverMutatesAndRanks() throws Exception {
        ResolvedEntityRepository repo = Mockito.mock(ResolvedEntityRepository.class);
        EntityManager em = Mockito.mock(EntityManager.class);
        Query q = Mockito.mock(Query.class);
        Mockito.when(em.createNativeQuery(Mockito.anyString())).thenReturn(q);
        Mockito.when(q.setParameter(Mockito.anyString(), Mockito.any())).thenReturn(q);
        Mockito.when(q.getResultList()).thenReturn(List.of());

        EntityMatchService svc = new EntityMatchService(repo);
        Field f = EntityMatchService.class.getDeclaredField("entityManager");
        f.setAccessible(true);
        f.set(svc, em);

        UUID iid = UUID.randomUUID();
        ResolvedEntity self = entity(iid, "Solvane Aggregate Quarry", Set.of());
        ResolvedEntity near = entity(iid, "Solvane Agregate Quarry", Set.of());
        ResolvedEntity far = entity(iid, "Zanzibar Mooring", Set.of());
        Mockito.when(repo.findById(self.getId())).thenReturn(java.util.Optional.of(self));
        Mockito.when(repo.findByInvestigationId(iid)).thenReturn(List.of(self, near, far));

        var out = svc.candidates(self.getId(), 10);
        assertEquals(2, out.size());
        // name-only contexts: typo pair ranks above unrelated
        assertTrue(out.get(0).candidateId().equals(near.getId()));
        Mockito.verify(repo, Mockito.never()).save(Mockito.any());
    }

    private static ResolvedEntity entity(UUID iid, String name, Set<String> aliases) {
        ResolvedEntity e = new ResolvedEntity();
        e.setId(UUID.randomUUID());
        e.setInvestigationId(iid);
        e.setKind("FACILITY");
        e.setCanonicalName(name);
        e.setAliases(new HashSet<>(aliases));
        e.setResolution("UNRESOLVED");
        e.setCreatedAt(new Timestamp(System.currentTimeMillis()));
        return e;
    }

    @Test
    void jaroWinklerSanity() {
        assertEquals(1.0, EntityMatchService.jaroWinkler("abc", "abc"));
        assertTrue(EntityMatchService.jaroWinkler("martha", "marhta") > 0.9);
        assertEquals(0.0, EntityMatchService.jaroWinkler("", "abc"));
    }
}
