package com.military.intelligence.service;

import com.military.intelligence.domain.ResolvedEntity;
import com.military.intelligence.repository.ResolvedEntityRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * joint entity-resolution scorer. Textual similarity (trigram +
 * Jaro-Winkler over canonical + aliases) × spatial proximity (haversine over
 * linked-evidence coordinates) × temporal overlap (linked-evidence times) ×
 * shared identifiers (evidence, publishers, URIs, aliases).
 *
 * score() is pure and proposes only: CONFIRMED / PROBABLE / POSSIBLE /
 * UNRESOLVED / REJECTED, always with reasons carrying the numbers. Merging
 * stays an explicit analyst action in EntityResolutionService.merge — this
 * service never mutates anything. Any dimension without data ABSTAINS
 * (recorded) instead of voting zero.
 */
@Service
public class EntityMatchService {

    public record EntityContext(UUID id, String kind, Set<String> names,
                                Set<UUID> evidenceIds, Set<String> publishers,
                                Set<String> sourceUris, List<double[]> coords,
                                List<Long> instants) {}

    public record MatchResult(UUID candidateId, String resolution,
                              Map<String, Object> breakdown, List<String> reasons) {}

    private final ResolvedEntityRepository repository;

    @PersistenceContext
    private EntityManager entityManager;

    public EntityMatchService(ResolvedEntityRepository repository) {
        this.repository = repository;
    }

    // ---- text similarity (pure) ----

    static Set<String> trigrams(String s) {
        String t = "  " + s + "  ";
        Set<String> out = new HashSet<>();
        for (int i = 0; i + 3 <= t.length(); i++) out.add(t.substring(i, i + 3));
        return out;
    }

    static double trigramJaccard(String a, String b) {
        Set<String> x = trigrams(a), y = trigrams(b);
        if (x.isEmpty() && y.isEmpty()) return 1.0;
        Set<String> inter = new HashSet<>(x);
        inter.retainAll(y);
        Set<String> union = new HashSet<>(x);
        union.addAll(y);
        return union.isEmpty() ? 1.0 : (double) inter.size() / union.size();
    }

    static double jaroWinkler(String s1, String s2) {
        if (s1.equals(s2)) return 1.0;
        int l1 = s1.length(), l2 = s2.length();
        if (l1 == 0 || l2 == 0) return 0.0;
        int matchDist = Math.max(l1, l2) / 2 - 1;
        boolean[] m1 = new boolean[l1], m2 = new boolean[l2];
        int matches = 0;
        for (int i = 0; i < l1; i++) {
            int lo = Math.max(0, i - matchDist), hi = Math.min(i + matchDist + 1, l2);
            for (int j = lo; j < hi; j++) {
                if (!m2[j] && s1.charAt(i) == s2.charAt(j)) {
                    m1[i] = true; m2[j] = true; matches++;
                    break;
                }
            }
        }
        if (matches == 0) return 0.0;
        double t = 0;
        int k = 0;
        for (int i = 0; i < l1; i++) {
            if (m1[i]) {
                while (!m2[k]) k++;
                if (s1.charAt(i) != s2.charAt(k)) t += 0.5;
                k++;
            }
        }
        double jaro = (matches / (double) l1 + matches / (double) l2 + (matches - t) / matches) / 3.0;
        int prefix = 0;
        for (int i = 0; i < Math.min(4, Math.min(l1, l2)); i++) {
            if (s1.charAt(i) == s2.charAt(i)) prefix++;
            else break;
        }
        return jaro + prefix * 0.1 * (1 - jaro);
    }

    static double namePairSim(String a, String b) {
        if (a.equals(b)) return 1.0;
        return 0.6 * trigramJaccard(a, b) + 0.4 * jaroWinkler(a, b);
    }

    static double haversineKm(double lat1, double lon1, double lat2, double lon2) {
        double r = 6371.0;
        double dLat = Math.toRadians(lat2 - lat1), dLon = Math.toRadians(lon2 - lon1);
        double s = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * r * Math.asin(Math.min(1.0, Math.sqrt(s)));
    }

    // ---- joint score (pure) ----

    public MatchResult score(EntityContext a, EntityContext b) {
        List<String> reasons = new ArrayList<>();
        Map<String, Object> breakdown = new LinkedHashMap<>();

        Set<String> na = normNames(a), nb = normNames(b);
        double nameSim = 0;
        boolean exact = false;
        Set<String> sharedNames = new HashSet<>(na);
        sharedNames.retainAll(nb);
        for (String x : na) {
            for (String y : nb) {
                if (x.equals(y)) {
                    exact = true;
                    nameSim = 1.0;
                } else {
                    nameSim = Math.max(nameSim, namePairSim(x, y));
                }
            }
        }
        if (na.isEmpty() || nb.isEmpty()) nameSim = 0;
        breakdown.put("nameSim", round3(nameSim));
        breakdown.put("nameExact", exact);
        reasons.add(String.format("name similarity = %.3f%s", nameSim,
                exact ? " (exact normalized match)" : ""));

        Double minKm = null;
        if (!a.coords().isEmpty() && !b.coords().isEmpty()) {
            double m = Double.MAX_VALUE;
            for (double[] p : a.coords()) {
                for (double[] q : b.coords()) {
                    m = Math.min(m, haversineKm(p[0], p[1], q[0], q[1]));
                }
            }
            minKm = m;
            reasons.add(String.format("nearest linked-observation distance = %.1f km", m));
        } else {
            reasons.add("spatial dimension abstains (one or both sides have no coordinates)");
        }
        breakdown.put("minKm", minKm == null ? null : round3(minKm));

        Boolean overlap = null;
        Long gapDays = null;
        if (!a.instants().isEmpty() && !b.instants().isEmpty()) {
            long a0 = a.instants().stream().min(Long::compare).get();
            long a1 = a.instants().stream().max(Long::compare).get();
            long b0 = b.instants().stream().min(Long::compare).get();
            long b1 = b.instants().stream().max(Long::compare).get();
            overlap = a0 <= b1 && b0 <= a1;
            gapDays = overlap ? 0 : Math.max(a0 - b1, b0 - a1) / 86_400_000L;
            reasons.add(overlap ? "linked-observation time ranges overlap"
                    : String.format("linked-observation time ranges disjoint (gap %d days)", gapDays));
        } else {
            reasons.add("temporal dimension abstains (one or both sides have no timestamps)");
        }
        breakdown.put("timeOverlap", overlap);
        breakdown.put("gapDays", gapDays);

        Set<UUID> sharedEv = new HashSet<>(a.evidenceIds());
        sharedEv.retainAll(b.evidenceIds());
        Set<String> sharedPub = new HashSet<>(a.publishers());
        sharedPub.retainAll(b.publishers());
        Set<String> sharedUri = new HashSet<>(a.sourceUris());
        sharedUri.retainAll(b.sourceUris());
        breakdown.put("sharedEvidence", sharedEv.size());
        breakdown.put("sharedPublishers", sharedPub.size());
        breakdown.put("sharedUris", sharedUri.size());
        if (!sharedEv.isEmpty() || !sharedPub.isEmpty() || !sharedUri.isEmpty() || !sharedNames.isEmpty()) {
            reasons.add(String.format("shared identifiers: %d evidence, %d publishers, %d source URIs, %d names",
                    sharedEv.size(), sharedPub.size(), sharedUri.size(), sharedNames.size()));
        }

        boolean geoNear1 = minKm != null && minKm <= 1.0;
        boolean geoNear25 = minKm != null && minKm <= 25.0;
        boolean geoFar = minKm != null && minKm > 500.0;
        boolean timeYes = Boolean.TRUE.equals(overlap);
        boolean timeNo = Boolean.FALSE.equals(overlap);
        // Affirmative difference: far apart AND disjoint in time. Either
        // alone is not enough (mobile entities exist; stale timestamps exist).
        boolean contradiction = geoFar && timeNo;

        String resolution;
        if ((exact && (!sharedEv.isEmpty() || geoNear1 || timeYes)
                || (!sharedUri.isEmpty() && nameSim >= 0.5))
                && !contradiction) {
            resolution = "CONFIRMED";
            reasons.add("verdict CONFIRMED: exact name plus corroborating dimension, or shared source identifier");
        } else if (exact && contradiction) {
            resolution = "PROBABLE";
            reasons.add("verdict PROBABLE (downgraded): exact name but far-apart and disjoint "
                    + "— possible namesake, analyst must decide");
        } else if (contradiction && !(exact && !sharedEv.isEmpty())) {
            resolution = "REJECTED";
            reasons.add("verdict REJECTED: far apart and disjoint in time — cannot be the same "
                    + "place-bound event/entity occurrence");
        } else if (nameSim >= 0.7 && (geoNear25 || timeYes || !sharedPub.isEmpty())) {
            resolution = "PROBABLE";
            reasons.add("verdict PROBABLE: strong name similarity plus one corroborating dimension");
        } else if ((nameSim >= 0.45 && (minKm != null || overlap != null
                    || !sharedEv.isEmpty() || !sharedPub.isEmpty() || !sharedUri.isEmpty()))
                || nameSim >= 0.8) {
            resolution = "POSSIBLE";
            reasons.add("verdict POSSIBLE: moderate name similarity with some signal, or strong name alone");
        } else if (nameSim < 0.3 && (geoFar || timeNo) && sharedEv.isEmpty() && sharedUri.isEmpty()) {
            resolution = "REJECTED";
            reasons.add("verdict REJECTED: weak name match plus a disagreeing dimension, zero shared identifiers");
        } else {
            resolution = "UNRESOLVED";
            reasons.add("verdict UNRESOLVED: insufficient agreeing or disagreeing signal");
        }
        breakdown.put("resolution", resolution);
        return new MatchResult(b.id(), resolution, breakdown, reasons);
    }

    private static Set<String> normNames(EntityContext e) {
        Set<String> out = new HashSet<>();
        for (String n : e.names()) {
            String s = EntityResolutionService.normalize(n);
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }

    // ---- context loading ----

    @SuppressWarnings("unchecked")
    public EntityContext loadContext(ResolvedEntity e) {
        Set<String> names = new HashSet<>();
        names.add(e.getCanonicalName());
        names.addAll(e.getAliases());
        List<Object> links = entityManager.createNativeQuery(
                "SELECT evidence_id FROM entity_evidence WHERE entity_id = :eid")
                .setParameter("eid", e.getId()).getResultList();
        Set<UUID> evIds = new HashSet<>();
        for (Object r : links) evIds.add((UUID) r);
        Set<String> pubs = new HashSet<>(), uris = new HashSet<>();
        List<double[]> coords = new ArrayList<>();
        List<Long> instants = new ArrayList<>();
        if (!evIds.isEmpty()) {
            List<Object[]> evs = entityManager.createNativeQuery(
                    "SELECT id, publisher, source_uri, observed_at, event_time, report_time, tactical_terrain_id "
                    + "FROM evidence WHERE id IN (:ids)")
                    .setParameter("ids", new ArrayList<>(evIds)).getResultList();
            Set<UUID> terrainIds = new HashSet<>();
            for (Object[] r : evs) {
                if (r[1] != null) pubs.add(String.valueOf(r[1]));
                if (r[2] != null) uris.add(String.valueOf(r[2]));
                for (int i = 3; i <= 5; i++) {
                    if (r[i] instanceof Timestamp t) instants.add(t.getTime());
                }
                if (r[6] != null) terrainIds.add((UUID) r[6]);
            }
            if (!terrainIds.isEmpty()) {
                List<Object[]> geo = entityManager.createNativeQuery(
                        "SELECT latitude, longitude FROM tactical_terrain WHERE id IN (:ids)")
                        .setParameter("ids", new ArrayList<>(terrainIds)).getResultList();
                for (Object[] r : geo) {
                    coords.add(new double[]{((Number) r[0]).doubleValue(), ((Number) r[1]).doubleValue()});
                }
            }
        }
        return new EntityContext(e.getId(), e.getKind(), names, evIds, pubs, uris, coords, instants);
    }

    /** Ranked match candidates for one entity within its investigation. Never merges. */
    public List<MatchResult> candidates(UUID entityId, int limit) {
        ResolvedEntity self = repository.findById(entityId)
                .orElseThrow(() -> new IllegalArgumentException("entity not found"));
        EntityContext ctx = loadContext(self);
        List<MatchResult> out = new ArrayList<>();
        for (ResolvedEntity other : repository.findByInvestigationId(self.getInvestigationId())) {
            if (other.getId().equals(entityId) || other.getMergedInto() != null) continue;
            out.add(score(ctx, loadContext(other)));
        }
        Map<String, Integer> rank = Map.of("CONFIRMED", 0, "PROBABLE", 1, "POSSIBLE", 2,
                "UNRESOLVED", 3, "REJECTED", 4);
        out.sort(Comparator.comparing((MatchResult m) -> rank.getOrDefault(m.resolution(), 3))
                .thenComparing(m -> -((Number) m.breakdown().getOrDefault("nameSim", 0.0)).doubleValue()));
        return out.stream().limit(Math.max(1, Math.min(limit, 50))).toList();
    }
}
