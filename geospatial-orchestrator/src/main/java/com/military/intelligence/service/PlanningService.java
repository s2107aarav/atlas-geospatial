package com.military.intelligence.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.military.intelligence.domain.CollectionGap;
import com.military.intelligence.domain.Evidence;
import com.military.intelligence.domain.Hypothesis;
import com.military.intelligence.domain.PlannedAction;
import com.military.intelligence.domain.StacScene;
import com.military.intelligence.repository.CollectionGapRepository;
import com.military.intelligence.repository.EvidenceRepository;
import com.military.intelligence.repository.HypothesisRepository;
import com.military.intelligence.repository.InvestigationRepository;
import com.military.intelligence.repository.PlannedActionRepository;
import com.military.intelligence.repository.StacSceneRepository;
import com.military.intelligence.service.collector.CollectorSupport;
import com.military.intelligence.service.collector.FirmsCollector;
import com.military.intelligence.service.collector.GdeltCollector;
import com.military.intelligence.service.collector.OpenMeteoCollector;
import com.military.intelligence.service.collector.OverpassCollector;
import com.military.intelligence.service.collector.RateLimitedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Proposes evidence collection for open hypotheses and gaps. Analysts complete
 * parameters and approve each action before deterministic collectors execute.
 * ADS-B and AIS actions remain proposals until a collector is configured.
 * Every transition is journaled; hypothesis conclusions remain analyst-owned.
 */
@Service
public class PlanningService {

    public static final String METHOD = "plan/1";
    static final Set<String> KINDS = Set.of("STAC_SEARCH", "GDELT_PULL", "WEATHER_PULL",
            "ANALYST_TASK", "OVERPASS_QUERY", "FIRMS_PULL", "ADSB_QUERY", "AIS_QUERY");
    static final Set<String> EXECUTABLE = Set.of("STAC_SEARCH", "GDELT_PULL", "WEATHER_PULL",
            "ANALYST_TASK", "OVERPASS_QUERY", "FIRMS_PULL");
    static final Set<String> STOPWORDS = Set.of("the", "a", "an", "of", "to", "in", "on", "for",
            "and", "or", "is", "are", "was", "were", "that", "this", "with", "from", "between",
            "into", "over", "whether", "has", "have", "had", "did", "does", "what", "which");

    private final PlannedActionRepository actions;
    private final InvestigationRepository investigations;
    private final HypothesisRepository hypotheses;
    private final HypothesisService hypothesisService;
    private final CollectionGapRepository gaps;
    private final CdseStacService stac;
    private final StacSceneRepository scenes;
    private final EvidenceRepository evidence;
    private final GdeltCollector gdelt;
    private final OpenMeteoCollector weather;
    private final OverpassCollector overpass;
    private final FirmsCollector firms;
    private final JournalService journal;
    private final TemporalContradictionService contradictions;
    private final ObjectMapper mapper;
    private final PlannedActionLifecycle lifecycle;

    public PlanningService(PlannedActionRepository actions, InvestigationRepository investigations,
                           HypothesisRepository hypotheses, HypothesisService hypothesisService,
                           CollectionGapRepository gaps, CdseStacService stac,
                           StacSceneRepository scenes, EvidenceRepository evidence,
                           GdeltCollector gdelt, OpenMeteoCollector weather,
                           OverpassCollector overpass, FirmsCollector firms,
                           JournalService journal, TemporalContradictionService contradictions,
                           ObjectMapper mapper, PlannedActionLifecycle lifecycle) {
        this.actions = actions;
        this.investigations = investigations;
        this.hypotheses = hypotheses;
        this.hypothesisService = hypothesisService;
        this.gaps = gaps;
        this.stac = stac;
        this.scenes = scenes;
        this.evidence = evidence;
        this.gdelt = gdelt;
        this.weather = weather;
        this.overpass = overpass;
        this.firms = firms;
        this.journal = journal;
        this.contradictions = contradictions;
        this.mapper = mapper;
        this.lifecycle = lifecycle;
    }

    // ---- validation (mirrors collector acceptance; execution re-checks) ----

    public Map<String, Object> validatedParams(String kind, Map<String, Object> params) {
        if (kind == null || !KINDS.contains(kind)) {
            throw new IllegalArgumentException("unknown action kind: " + kind);
        }
        Map<String, Object> p = params == null ? Map.of() : params;
        Map<String, Object> out = new LinkedHashMap<>();
        switch (kind) {
            case "STAC_SEARCH" -> {
                double[] box = CdseStacService.requireBbox(parseBbox(p.get("bbox")));
                Instant from = CdseStacService.requireInstant(str(p.get("datetimeFrom")), "datetimeFrom");
                Instant to = CdseStacService.requireInstant(str(p.get("datetimeTo")), "datetimeTo");
                if (from.isAfter(to)) throw new IllegalArgumentException("datetimeFrom must be <= datetimeTo");
                Double cloud = p.get("cloudMax") == null ? null : Double.parseDouble(String.valueOf(p.get("cloudMax")));
                if (cloud != null && (cloud.isNaN() || cloud < 0 || cloud > 100)) {
                    throw new IllegalArgumentException("cloudMax must be 0..100");
                }
                int limit = p.get("limit") == null ? 5 : Integer.parseInt(String.valueOf(p.get("limit")));
                if (limit < 1 || limit > 10) throw new IllegalArgumentException("limit must be 1..10");
                out.put("bbox", box[0] + "," + box[1] + "," + box[2] + "," + box[3]);
                out.put("datetimeFrom", from.toString());
                out.put("datetimeTo", to.toString());
                if (cloud != null) out.put("cloudMax", cloud);
                out.put("limit", limit);
            }
            case "GDELT_PULL" -> {
                String q = str(p.get("query"));
                if (q == null || q.isBlank() || q.length() > 300) {
                    throw new IllegalArgumentException("GDELT query 1..300 chars required");
                }
                String span = p.get("timespan") == null ? "7d" : str(p.get("timespan")).trim();
                if (!span.matches("\\d+[hd]")) throw new IllegalArgumentException("timespan like 24h or 7d");
                out.put("query", q.trim());
                out.put("timespan", span);
            }
            case "WEATHER_PULL" -> {
                double lat = num(p.get("lat"), "lat"), lon = num(p.get("lon"), "lon");
                if (lat < -90 || lat > 90 || lon < -180 || lon > 180) {
                    throw new IllegalArgumentException("lat/lon out of range");
                }
                String s = str(p.get("startDate")), e = str(p.get("endDate"));
                if (s == null || e == null) throw new IllegalArgumentException("startDate/endDate required");
                out.put("lat", lat);
                out.put("lon", lon);
                out.put("startDate", s);
                out.put("endDate", e);
            }
            case "ANALYST_TASK" -> {
                // human-executed; rationale carries the task
            }
            case "OVERPASS_QUERY" -> {
                OverpassCollector.requireBbox(str(p.get("bbox")));
                List<String> tags = tagsOf(p.get("tags"));
                OverpassCollector.requireTags(tags);
                out.put("bbox", str(p.get("bbox")));
                out.put("tags", tags);
            }
            case "FIRMS_PULL" -> {
                FirmsCollector.requireArea(str(p.get("area")));
                String src = p.get("source") == null ? "VIIRS_SNPP_NRT" : str(p.get("source")).trim();
                if (!FirmsCollector.SOURCES.contains(src)) {
                    throw new IllegalArgumentException("FIRMS source must be one of " + FirmsCollector.SOURCES);
                }
                int days = p.get("dayRange") == null ? 2 : Integer.parseInt(String.valueOf(p.get("dayRange")));
                if (days < 1 || days > FirmsCollector.MAX_DAYS) {
                    throw new IllegalArgumentException("dayRange must be 1.." + FirmsCollector.MAX_DAYS);
                }
                if (p.get("date") != null) FirmsCollector.requireDate(str(p.get("date")));
                out.put("area", str(p.get("area")));
                out.put("source", src);
                out.put("dayRange", days);
                if (p.get("date") != null) out.put("date", str(p.get("date")));
            }
            default -> {
                // reserved kinds: proposable, never executable yet
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<String> tagsOf(Object v) {
        if (!(v instanceof List<?> l) || l.isEmpty()) {
            throw new IllegalArgumentException("tags (1..4 allowlisted keys) required");
        }
        List<String> out = new ArrayList<>();
        for (Object o : l) out.add(String.valueOf(o));
        return out;
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static double num(Object o, String field) {
        if (o == null) throw new IllegalArgumentException(field + " required");
        try {
            return Double.parseDouble(String.valueOf(o));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(field + " must be numeric");
        }
    }

    private static double[] parseBbox(Object v) {
        if (v == null) throw new IllegalArgumentException("bbox [west,south,east,north] required");
        if (v instanceof List<?> l) {
            if (l.size() != 4) throw new IllegalArgumentException("bbox [west,south,east,north] required");
            double[] out = new double[4];
            for (int i = 0; i < 4; i++) out[i] = Double.parseDouble(String.valueOf(l.get(i)));
            return out;
        }
        String[] parts = String.valueOf(v).split(",");
        if (parts.length != 4) throw new IllegalArgumentException("bbox [west,south,east,north] required");
        double[] out = new double[4];
        for (int i = 0; i < 4; i++) out[i] = Double.parseDouble(parts[i].trim());
        return out;
    }

    // ---- propose ----

    static List<String> keywords(String statement) {
        List<String> out = new ArrayList<>();
        if (statement == null) return out;
        for (String w : statement.toLowerCase().replaceAll("[^a-z ]", " ").split("\\s+")) {
            if (w.length() > 3 && !STOPWORDS.contains(w) && !out.contains(w)) out.add(w);
            if (out.size() >= 6) break;
        }
        return out;
    }

    @Transactional
    public List<PlannedAction> propose(UUID iid, UUID h1, UUID h2) {
        requireInvestigation(iid);
        List<PlannedAction> out = new ArrayList<>();
        List<Hypothesis> hyps = hypotheses.findByInvestigationId(iid);
        Hypothesis a = h1 == null ? null : hypotheses.findById(h1).orElse(null);
        Hypothesis b = h2 == null ? null : hypotheses.findById(h2).orElse(null);
        if (a == null || b == null) {
            List<Hypothesis> open = hyps.stream()
                    .filter(h -> "OPEN".equals(h.getStatus()) && !"AUTO_RED_TEAM".equals(h.getOrigin()))
                    .toList();
            if (open.size() >= 2) {
                a = open.get(0);
                b = open.get(1);
            }
        }
        if (a != null && b != null) {
            List<String> terms = keywords(a.getStatement());
            terms.removeAll(keywords(b.getStatement()));
            if (!terms.isEmpty()) {
                out.add(newAction(iid, "GDELT_PULL",
                        Map.of("query", String.join(" ", terms.subList(0, Math.min(4, terms.size()))),
                                "timespan", "7d"),
                        "Discriminate H1 vs H2: reporting that mentions H1's distinctive terms ("
                        + String.join(", ", terms) + ") tests H1 without testing H2. "
                        + "Heuristic keyword split, not semantic analysis.",
                        0.65, new UUID[]{a.getId(), b.getId()}, null));
            } else {
                out.add(newAction(iid, "ANALYST_TASK", Map.of(),
                        "H1 and H2 share all keywords — no discriminative query derivable. "
                        + "Analyst: state what single observation would separate them.",
                        0.3, new UUID[]{a.getId(), b.getId()}, null));
            }
        }
        for (CollectionGap g : gaps.findByInvestigationId(iid)) {
            if (!"OPEN".equals(g.getStatus())) continue;
            String need = g.getNeededType() == null ? "" : g.getNeededType().toUpperCase();
            if (need.contains("SATELLITE") || need.contains("IMAGERY") || need.contains("OPTICAL")) {
                out.add(newAction(iid, "STAC_SEARCH", Map.of(),
                        "Open gap asks for imagery (" + g.getDescription()
                        + "). Analyst must supply bbox + window at approval — none is guessed.",
                        0.6, null, g.getId()));
            } else if (need.contains("WEATHER") || need.contains("CLIMATE") || need.contains("CONTEXT")) {
                out.add(newAction(iid, "WEATHER_PULL", Map.of(),
                        "Open gap asks for context (" + g.getDescription()
                        + "). Analyst must supply lat/lon/dates at approval.",
                        0.4, null, g.getId()));
            } else {
                out.add(newAction(iid, "ANALYST_TASK", Map.of(),
                        "Open gap needs human collection planning: " + g.getDescription(),
                        0.35, null, g.getId()));
            }
            if (out.size() >= 10) break;
        }
        for (PlannedAction p : out) {
            actions.save(p);
            journal.appendQuiet(iid, "planner",
                    "PLAN_PROPOSED", p.getKind() + " " + p.getId() + " :: " + p.getRationale());
        }
        return out;
    }

    private PlannedAction newAction(UUID iid, String kind, Map<String, Object> params,
                                    String rationale, double gain, UUID[] hids, UUID gapId) {
        // params may be intentionally incomplete (analyst completes at approval)
        PlannedAction p = new PlannedAction();
        p.setId(UUID.randomUUID());
        p.setInvestigationId(iid);
        p.setKind(kind);
        try {
            p.setParams(mapper.writeValueAsString(params));
        } catch (Exception e) {
            throw new IllegalStateException("params serialization failed");
        }
        p.setRationale(rationale);
        p.setExpectedGain((float) gain);
        p.setHypothesisIds(hids);
        p.setGapId(gapId);
        p.setStatus("PROPOSED");
        p.setCreatedAt(new java.sql.Timestamp(System.currentTimeMillis()));
        return p;
    }

    // ---- decide (analyst gate) ----

    @Transactional
    public PlannedAction decide(UUID investigationId, UUID actionId, boolean approve, String analyst,
                                Map<String, Object> paramOverride) {
        PlannedAction p = actions.findForUpdate(actionId)
                .orElseThrow(() -> new IllegalArgumentException("action not found"));
        if (investigationId == null || !investigationId.equals(p.getInvestigationId())) {
            throw new IllegalArgumentException("action belongs to another investigation");
        }
        if (!"PROPOSED".equals(p.getStatus())) {
            throw new IllegalArgumentException("action already decided: " + p.getStatus());
        }
        if (analyst == null || analyst.isBlank()) {
            throw new IllegalArgumentException("analyst required");
        }
        Map<String, Object> params = readParams(p);
        if (paramOverride != null) params.putAll(paramOverride);
        if (approve) {
            // incomplete proposals become valid here — or stay rejected with reasons
            validatedParams(p.getKind(), params);
            try {
                p.setParams(mapper.writeValueAsString(params));
            } catch (Exception e) {
                throw new IllegalStateException("params serialization failed");
            }
            p.setStatus("APPROVED");
        } else {
            p.setStatus("REJECTED");
        }
        p.setDecidedBy(analyst.trim());
        p.setDecidedAt(new java.sql.Timestamp(System.currentTimeMillis()));
        actions.save(p);
        journal.appendQuiet(p.getInvestigationId(), analyst.trim(),
                "PLAN_DECIDED", p.getKind() + " " + p.getId() + " -> " + p.getStatus());
        return p;
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> readParams(PlannedAction p) {
        if (p.getParams() == null || p.getParams().isBlank()) return new LinkedHashMap<>();
        try {
            return mapper.readValue(p.getParams(), new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            throw new IllegalStateException("stored params unreadable");
        }
    }

    // ---- execute (deterministic collectors only) ----

    public PlannedAction execute(UUID investigationId, UUID actionId) {
        PlannedAction p = lifecycle.claim(investigationId, actionId);
        List<UUID> produced;
        try {
            if (!EXECUTABLE.contains(p.getKind())) {
                throw new IllegalStateException("collector unbound (" + p.getKind() + "); execution refused");
            }
            Map<String, Object> params = validatedParams(p.getKind(), readParams(p));
            produced = switch (p.getKind()) {
                case "STAC_SEARCH" -> executeStac(p, params);
                case "GDELT_PULL" -> executeGdelt(p, params);
                case "WEATHER_PULL" -> executeWeather(p, params);
                case "OVERPASS_QUERY" -> executeOverpass(p, params);
                case "FIRMS_PULL" -> executeFirms(p, params);
                case "ANALYST_TASK" -> List.of();
                default -> throw new IllegalStateException("unbound kind: " + p.getKind());
            };
        } catch (Exception e) {
            String error = e.getMessage() == null ? "collector failed" : e.getMessage();
            return lifecycle.finish(investigationId, actionId, List.of(), error);
        }
        return lifecycle.finish(investigationId, actionId, produced, null);
    }

    private List<UUID> executeStac(PlannedAction p, Map<String, Object> params) {
        double[] box = parseBbox(params.get("bbox"));
        CdseStacService.SearchResult r = stac.search(box,
                String.valueOf(params.get("datetimeFrom")), String.valueOf(params.get("datetimeTo")),
                params.get("cloudMax") == null ? null : Double.parseDouble(String.valueOf(params.get("cloudMax"))),
                (Integer) params.get("limit"));
        List<UUID> out = new ArrayList<>();
        for (StacScene s : r.scenes()) {
            StacScene row = scenes.findByInvestigationIdAndCollectionAndItemId(p.getInvestigationId(), s.getCollection(), s.getItemId())
                    .orElseGet(() -> {
                        s.setId(UUID.randomUUID());
                        s.setInvestigationId(p.getInvestigationId());
                        s.setContentHash(CollectorSupport.sha256(CdseStacService.canonicalBytes(s)));
                        s.setCreatedAt(new java.sql.Timestamp(System.currentTimeMillis()));
                        return scenes.save(s);
                    });
            Evidence e = new Evidence();
            e.setId(UUID.randomUUID());
            e.setInvestigationId(p.getInvestigationId());
            e.setSourceType("SATELLITE_SCENE");
            e.setSourceUri(row.getSelfUrl());
            e.setPublisher("ESA Copernicus");
            e.setMime("application/geo+json");
            e.setSha256(row.getContentHash());
            e.setIngestMethod("CDSE_STAC");
            e.setTransformChain("[\"cdse-stac-search\",\"scene-ledger\",\"plan-executed\"]");
            e.setStrength("DIRECT_OBSERVATION");
            e.setSynthetic(false);
            e.setObservedAt(row.getAcquiredAt());
            e.setTimePrecision("exact");
            e.setCollectedAt(new java.sql.Timestamp(System.currentTimeMillis()));
            e.setAnalystNote("Planned collection " + p.getId() + ": " + row.getItemId());
            evidence.save(e);
            out.add(e.getId());
        }
        return out;
    }

    private List<UUID> executeGdelt(PlannedAction p, Map<String, Object> params) {
        List<Evidence> rows = gdelt.collectMany(p.getInvestigationId(),
                String.valueOf(params.get("query")), String.valueOf(params.get("timespan")));
        evidence.saveAll(rows);
        List<UUID> out = new ArrayList<>();
        for (Evidence e : rows) out.add(e.getId());
        return out;
    }

    private List<UUID> executeWeather(PlannedAction p, Map<String, Object> params) {
        Evidence row = weather.collect(p.getInvestigationId(), params);
        evidence.save(row);
        return List.of(row.getId());
    }

    private List<UUID> executeOverpass(PlannedAction p, Map<String, Object> params) {
        @SuppressWarnings("unchecked")
        List<String> tags = (List<String>) params.get("tags");
        List<Evidence> rows = overpass.collectMany(p.getInvestigationId(),
                String.valueOf(params.get("bbox")), tags);
        evidence.saveAll(rows);
        List<UUID> out = new ArrayList<>();
        for (Evidence e : rows) out.add(e.getId());
        return out;
    }

    private List<UUID> executeFirms(PlannedAction p, Map<String, Object> params) {
        List<Evidence> rows = firms.collectMany(p.getInvestigationId(),
                String.valueOf(params.get("area")), String.valueOf(params.get("source")),
                (Integer) params.get("dayRange"),
                params.get("date") == null ? null : String.valueOf(params.get("date")));
        evidence.saveAll(rows);
        List<UUID> out = new ArrayList<>();
        for (Evidence e : rows) out.add(e.getId());
        return out;
    }

    // ---- read + recompute snapshot ----

    public List<PlannedAction> list(UUID iid) {
        requireInvestigation(iid);
        return actions.findByInvestigationIdOrderByCreatedAtDesc(iid);
    }

    public Map<String, Object> recompute(UUID iid) {
        requireInvestigation(iid);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("method", METHOD);
        long openGaps = gaps.findByInvestigationId(iid).stream()
                .filter(g -> "OPEN".equals(g.getStatus())).count();
        out.put("openGaps", openGaps);
        try {
            out.put("contradictions", contradictions.analyze(iid).size());
        } catch (Exception e) {
            out.put("contradictions", "unavailable");
        }
        out.put("actions", actions.findByInvestigationIdOrderByCreatedAtDesc(iid).size());
        return out;
    }

    private void requireInvestigation(UUID iid) {
        if (iid == null || !investigations.existsById(iid)) {
            throw new IllegalArgumentException("investigation not found");
        }
    }
}
