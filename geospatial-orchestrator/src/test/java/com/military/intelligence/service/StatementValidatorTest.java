package com.military.intelligence.service;

import com.military.intelligence.domain.StatementTag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class StatementValidatorTest {

    private final StatementValidator validator = new StatementValidator();

    @Test
    void sourceFactRequiresEvidence() {
        var noCite = new StatementValidator.CheckedStatement(
                StatementTag.SOURCE_FACT, "Change occurred", List.of(), null);
        assertThrows(IllegalArgumentException.class, () -> validator.validate(noCite));

        var cited = new StatementValidator.CheckedStatement(
                StatementTag.SOURCE_FACT, "Change occurred", List.of(UUID.randomUUID()), null);
        assertEquals(cited, validator.validate(cited));
    }

    @Test
    void modelInferenceRequiresModelRef() {
        var noRef = new StatementValidator.CheckedStatement(
                StatementTag.MODEL_INFERENCE, "Embedding diverged", List.of(), null);
        assertThrows(IllegalArgumentException.class, () -> validator.validate(noRef));

        var refd = new StatementValidator.CheckedStatement(
                StatementTag.MODEL_INFERENCE, "Embedding diverged", List.of(), "Prithvi-EO-1.0-100M@f3a9ea7");
        assertEquals(refd, validator.validate(refd));
    }

    @Test
    void analystAndInsufficientNeedNoCitation() {
        var judgment = new StatementValidator.CheckedStatement(
                StatementTag.ANALYST_ASSESSMENT, "I assess activity likely increased", List.of(), null);
        assertEquals(judgment, validator.validate(judgment));

        var thin = new StatementValidator.CheckedStatement(
                StatementTag.INSUFFICIENT_EVIDENCE, "Single ambiguous source", List.of(), null);
        assertEquals(thin, validator.validate(thin));
    }

    @Test
    void blankTextAndNullTagRejected() {
        assertThrows(IllegalArgumentException.class, () -> validator.validate(
                new StatementValidator.CheckedStatement(StatementTag.SOURCE_FACT, "  ", List.of(UUID.randomUUID()), null)));
        assertThrows(IllegalArgumentException.class, () -> validator.validate(
                new StatementValidator.CheckedStatement(null, "text", List.of(), null)));
    }

    @Test
    void groundedRequiresExistingCaseEvidence() {
        var repo = org.mockito.Mockito.mock(
                com.military.intelligence.repository.EvidenceRepository.class);
        var v = new StatementValidator(repo);
        UUID iid = UUID.randomUUID();
        var e = new com.military.intelligence.domain.Evidence();
        UUID eid = UUID.randomUUID();
        e.setId(eid);
        e.setInvestigationId(iid);
        e.setProvenanceClass("REAL");
        org.mockito.Mockito.when(repo.findAllById(org.mockito.ArgumentMatchers.any()))
                .thenAnswer(i -> {
                    java.util.Collection<UUID> ids = (java.util.Collection<UUID>) i.getArgument(0);
                    return ids.contains(eid) ? List.of(e) : List.of();
                });
        var ok = new StatementValidator.CheckedStatement(
                StatementTag.SOURCE_FACT, "Change occurred", List.of(eid), null);
        assertEquals("REAL", v.validateGrounded(iid, ok).tiers().get(eid));
        var missing = new StatementValidator.CheckedStatement(
                StatementTag.SOURCE_FACT, "Phantom", List.of(UUID.randomUUID()), null);
        assertThrows(IllegalStateException.class, () -> v.validateGrounded(iid, missing));
        var foreign = new StatementValidator.CheckedStatement(
                StatementTag.SOURCE_FACT, "Borrowed", List.of(eid), null);
        assertThrows(IllegalStateException.class,
                () -> v.validateGrounded(UUID.randomUUID(), foreign));
    }

    @Test
    void groundedWithoutRepositoryRefuses() {
        var s = new StatementValidator.CheckedStatement(
                StatementTag.SOURCE_FACT, "x", List.of(UUID.randomUUID()), null);
        assertThrows(IllegalStateException.class,
                () -> validator.validateGrounded(UUID.randomUUID(), s));
    }
}
