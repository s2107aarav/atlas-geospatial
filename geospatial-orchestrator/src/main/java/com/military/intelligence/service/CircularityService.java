package com.military.intelligence.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * derivative-source detection over MiniLM vectors. Pairs at or
 * above threshold are flagged DERIVATIVE_CANDIDATE with the cosine stated —
 * never auto-merged, never deleted. Independent origins for a hypothesis are
 * the connected components of that graph: "seven documents, one press release"
 * counts as one origin. Threshold is a documented heuristic for near-duplicate
 * press text, not a calibrated probability.
 */
@Service
public class CircularityService {

    public static final double DUPLICATE_THRESHOLD = 0.94;

    @PersistenceContext
    private EntityManager entityManager;

    public record DocVec(UUID evidenceId, String sourceType, String excerpt, float[] vec) {}

    public static double cosine(float[] a, float[] b) {
        double dot = 0, na = 0, nb = 0;
        for (int i = 0; i < Math.min(a.length, b.length); i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        if (na == 0 || nb == 0) return 0;
        return dot / (Math.sqrt(na) * Math.sqrt(nb));
    }

    public static float[] parseVectorLiteral(String s) {
        String t = s.trim();
        if (t.startsWith("[")) t = t.substring(1);
        if (t.endsWith("]")) t = t.substring(0, t.length() - 1);
        if (t.isBlank()) return new float[0];
        String[] parts = t.split(",");
        float[] out = new float[parts.length];
        for (int i = 0; i < parts.length; i++) out[i] = Float.parseFloat(parts[i].trim());
        return out;
    }

    /** Mean-pooled doc vectors for an investigation (mean over chunks, in Java —
     *  pgvector has no AVG aggregate; the mean is over stored chunk rows). */
    @SuppressWarnings("unchecked")
    public List<DocVec> docVectors(UUID investigationId) {
        List<Object[]> rows = entityManager.createNativeQuery(
                "SELECT e.id, e.source_type, t.text_excerpt, t.embedding::text "
                + "FROM text_embedding t JOIN evidence e ON e.id = t.evidence_id "
                + "WHERE e.investigation_id = :iid AND e.synthetic = FALSE "
                + "ORDER BY e.id")
                .setParameter("iid", investigationId)
                .getResultList();
        Map<UUID, List<float[]>> byDoc = new HashMap<>();
        Map<UUID, String[]> meta = new HashMap<>();
        for (Object[] r : rows) {
            try {
                UUID id = (UUID) r[0];
                byDoc.computeIfAbsent(id, k -> new ArrayList<>())
                        .add(parseVectorLiteral(String.valueOf(r[3])));
                meta.putIfAbsent(id, new String[]{String.valueOf(r[1]),
                        r[2] == null ? "" : String.valueOf(r[2])});
            } catch (Exception ignored) {
            }
        }
        List<DocVec> out = new ArrayList<>();
        for (Map.Entry<UUID, List<float[]>> en : byDoc.entrySet()) {
            List<float[]> vs = en.getValue();
            if (vs == null || vs.isEmpty()) continue;
            int dim = vs.get(0).length;
            if (dim == 0) continue;
            float[] mean = new float[dim];
            int count = 0;
            for (float[] v : vs) {
                if (v == null || v.length != dim) continue;
                for (int i = 0; i < dim; i++) mean[i] += v[i];
                count++;
            }
            if (count == 0) continue;
            for (int i = 0; i < dim; i++) mean[i] /= count;
            String[] m = meta.get(en.getKey());
            out.add(new DocVec(en.getKey(), m[0], m[1], mean));
        }
        return out;
    }

    public List<Map<String, Object>> derivativePairs(UUID investigationId) {
        List<DocVec> docs = docVectors(investigationId);
        List<Map<String, Object>> pairs = new ArrayList<>();
        for (int i = 0; i < docs.size(); i++) {
            for (int j = i + 1; j < docs.size(); j++) {
                double c = cosine(docs.get(i).vec(), docs.get(j).vec());
                if (c >= DUPLICATE_THRESHOLD) {
                    Map<String, Object> p = new HashMap<>();
                    p.put("a", docs.get(i).evidenceId());
                    p.put("b", docs.get(j).evidenceId());
                    p.put("cosine", c);
                    p.put("verdict", "DERIVATIVE_CANDIDATE");
                    pairs.add(p);
                }
            }
        }
        pairs.sort((x, y) -> Double.compare((Double) y.get("cosine"), (Double) x.get("cosine")));
        return pairs.size() > 50 ? pairs.subList(0, 50) : pairs;
    }

    /** Connected components over threshold pairs, restricted to the given ids. */
    public static int components(List<UUID> ids, List<Map<String, Object>> pairs) {
        Map<UUID, UUID> parent = new HashMap<>();
        for (UUID id : ids) parent.put(id, id);
        java.util.function.Function<UUID, UUID> find = new java.util.function.Function<>() {
            @Override
            public UUID apply(UUID x) {
                UUID p = parent.get(x);
                if (p == null || p.equals(x)) return x;
                UUID r = this.apply(p);
                parent.put(x, r);
                return r;
            }
        };
        for (Map<String, Object> p : pairs) {
            UUID a = (UUID) p.get("a"), b = (UUID) p.get("b");
            if (parent.containsKey(a) && parent.containsKey(b)) {
                parent.put(find.apply(a), find.apply(b));
            }
        }
        java.util.Set<UUID> roots = new java.util.HashSet<>();
        for (UUID id : ids) roots.add(find.apply(id));
        return roots.size();
    }

    /** Derivative-adjusted origin count for one hypothesis's SUPPORTS evidence. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> originsForHypothesis(UUID hypothesisId, UUID investigationId) {
        List<UUID> supporting = entityManager.createNativeQuery(
                "SELECT evidence_id FROM hypothesis_evidence WHERE hypothesis_id = :hid AND stance = 'SUPPORTS'")
                .setParameter("hid", hypothesisId)
                .getResultList().stream().map(o -> (UUID) o).toList();
        List<Map<String, Object>> pairs = derivativePairs(investigationId).stream()
                .filter(p -> supporting.contains(p.get("a")) && supporting.contains(p.get("b")))
                .toList();
        Map<String, Object> out = new HashMap<>();
        out.put("supportingCount", supporting.size());
        out.put("independentOrigins", components(supporting, pairs));
        out.put("derivativePairs", pairs);
        return out;
    }
}
