package com.military.intelligence.service;

import com.military.intelligence.domain.Evidence;
import com.military.intelligence.repository.EvidenceRepository;
import com.military.intelligence.repository.InvestigationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** A manifest of REAL evidence commitments and its independently computable Merkle root. */
@Service
public class EvidencePackService {

    private final EvidenceRepository evidence;
    private final InvestigationRepository investigations;
    private final RlsService rls;

    public EvidencePackService(EvidenceRepository evidence, InvestigationRepository investigations, RlsService rls) {
        this.evidence = evidence;
        this.investigations = investigations;
        this.rls = rls;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> buildPack(UUID investigationId) {
        var investigation = investigations.findById(investigationId)
                .orElseThrow(() -> new IllegalArgumentException("investigation not found"));
        // See every tier for exclusion counts. Only validated REAL commitments leave this service.
        List<Evidence> all = rls.asTraining(() -> evidence.findByInvestigationId(investigationId));
        List<Evidence> real = all.stream().filter(e -> "REAL".equals(e.getProvenanceClass())).toList();
        long synthetic = all.stream().filter(e -> "SYNTHETIC".equals(e.getProvenanceClass())).count();

        List<String> leaves = real.stream().map(EvidencePackService::leaf).sorted().toList();
        List<Map<String, String>> manifest = real.stream().map(e -> Map.of(
                "id", e.getId().toString(), "source_type", e.getSourceType(),
                "sha256", e.getSha256(), "chain_hash", e.getChainHash(), "provenance", "REAL")).toList();

        Map<String, Object> pack = new LinkedHashMap<>();
        pack.put("investigation", Map.of("id", investigation.getId(), "title", investigation.getTitle()));
        pack.put("packVersion", "vep/1");
        pack.put("realEvidence", manifest);
        pack.put("excludedSynthetic", synthetic);
        pack.put("excludedUnverified", all.size() - synthetic - real.size());
        pack.put("merkleRoot", merkleRoot(leaves));
        pack.put("leafCount", leaves.size());
        pack.put("verify", Map.of(
                "leaf", "Sort chain_hash|sha256|id strings, SHA-256 each, then hash sibling bytes. Duplicate odd siblings.",
                "scope", "REAL evidence commitments only. Reference digests are supplied with the manifest.",
                "limit", "The root can be compared with a separately retained root. It does not authenticate the source bytes."));
        return pack;
    }

    private static String leaf(Evidence e) {
        if (Boolean.TRUE.equals(e.getSynthetic()) || !isDigest(e.getChainHash()) || !isDigest(e.getSha256())) {
            throw new IllegalStateException("REAL evidence " + e.getId() + " lacks a valid commitment");
        }
        return e.getChainHash() + "|" + e.getSha256() + "|" + e.getId();
    }

    private static boolean isDigest(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }

    public static String merkleRoot(List<String> leaves) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            List<byte[]> level = new ArrayList<>();
            for (String leaf : leaves) level.add(sha.digest(leaf.getBytes(StandardCharsets.UTF_8)));
            if (level.isEmpty()) return HexFormat.of().formatHex(sha.digest(new byte[0]));
            while (level.size() > 1) {
                List<byte[]> next = new ArrayList<>();
                for (int i = 0; i < level.size(); i += 2) {
                    sha.update(level.get(i));
                    next.add(sha.digest(level.get(Math.min(i + 1, level.size() - 1))));
                }
                level = next;
            }
            return HexFormat.of().formatHex(level.get(0));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
