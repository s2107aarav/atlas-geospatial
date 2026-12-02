package com.military.intelligence.service;

import com.military.intelligence.domain.JournalEntry;
import com.military.intelligence.repository.JournalEntryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.security.MessageDigest;
import java.sql.Timestamp;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * append-only journal. Every analyst write appends
 * hash(prev_hash || investigation || actor || action || detail || created_at).
 * verify() recomputes the chain; any tampered row breaks it. Best-effort from
 * callers: journaling must never fail the underlying analyst action.
 */
@Service
public class JournalService {

    private static final Logger log = LoggerFactory.getLogger(JournalService.class);

    private final JournalEntryRepository repo;

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<JournalService> transactionalSelf;

    public JournalService(JournalEntryRepository repo) {
        this.repo = repo;
    }

    public static String chainHash(String prev, UUID iid, String actor, String action,
                                   String detail, Timestamp at) {
        try {
            String canonical = (prev == null ? "-" : prev) + "|" + iid + "|" + actor + "|"
                    + action + "|" + (detail == null ? "" : detail) + "|" + at.getTime();
            byte[] h = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : h) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("Hash unavailable", e);
        }
    }

    @org.springframework.transaction.annotation.Transactional
    public JournalEntry append(UUID investigationId, String actor, String action, String detail) {
        if (entityManager != null) {
            entityManager.createNativeQuery("SELECT id FROM investigation WHERE id = :iid FOR UPDATE")
                    .setParameter("iid", investigationId).getSingleResult();
        }
        List<JournalEntry> existing = repo.findByInvestigationIdOrderByCreatedAtAscIdAsc(investigationId);
        String prev = existing.isEmpty() ? null : existing.get(existing.size() - 1).getHash();
        long previousAt = existing.isEmpty() ? 0 : existing.get(existing.size() - 1).getCreatedAt().getTime();
        Timestamp at = new Timestamp(Math.max(System.currentTimeMillis(), previousAt + 1));
        JournalEntry e = new JournalEntry();
        e.setId(UUID.randomUUID());
        e.setInvestigationId(investigationId);
        e.setActor(actor != null ? actor : "analyst");
        e.setAction(action);
        e.setDetail(detail);
        e.setPrevHash(prev);
        e.setHash(chainHash(prev, investigationId, e.getActor(), action, detail, at));
        e.setCreatedAt(at);
        return repo.save(e);
    }

    public void appendQuiet(UUID investigationId, String actor, String action, String detail) {
        try {
            transactionalSelf.getObject().append(investigationId, actor, action, detail);
        } catch (Exception ex) {
            log.warn("Best-effort journal append failed for investigation={} action={}: {}",
                    investigationId, action, ex.getMessage());
        }
    }

    public Map<String, Object> verify(UUID investigationId) {
        List<JournalEntry> rows = repo.findByInvestigationIdOrderByCreatedAtAscIdAsc(investigationId);
        String prev = null;
        for (JournalEntry e : rows) {
            String expect = chainHash(prev, investigationId, e.getActor(), e.getAction(),
                    e.getDetail(), e.getCreatedAt());
            if (!java.util.Objects.equals(prev, e.getPrevHash()) || !expect.equals(e.getHash())) {
                Map<String, Object> out = new HashMap<>();
                out.put("valid", false);
                out.put("entries", rows.size());
                out.put("brokenAt", e.getId());
                return out;
            }
            prev = e.getHash();
        }
        Map<String, Object> out = new HashMap<>();
        out.put("valid", true);
        out.put("entries", rows.size());
        return out;
    }

    public List<JournalEntry> list(UUID investigationId) {
        return repo.findByInvestigationIdOrderByCreatedAtAscIdAsc(investigationId);
    }
}
