package com.military.intelligence.service;

import com.military.intelligence.domain.JournalEntry;
import com.military.intelligence.repository.JournalEntryRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;

class JournalServiceTest {

    private List<JournalEntry> store;
    private JournalService service;

    private void setup() {
        store = new ArrayList<>();
        JournalEntryRepository repo = Mockito.mock(JournalEntryRepository.class);
        Mockito.when(repo.save(any())).thenAnswer(i -> {
            JournalEntry e = i.getArgument(0);
            store.add(e);
            return e;
        });
        Mockito.when(repo.findByInvestigationIdOrderByCreatedAtAscIdAsc(any()))
                .thenAnswer(i -> new ArrayList<>(store));
        service = new JournalService(repo);
    }

    @Test
    void chainVerifiesAcrossAppends() {
        setup();
        UUID iid = UUID.randomUUID();
        service.append(iid, "a1", "HYPOTHESIS_STATUS", "h1 -> SUPPORTED");
        service.append(iid, "a1", "GAP_ADDRESSED", "g1");
        service.append(iid, "a2", "ENTITY_MERGE", "e1 <- e2");
        var out = service.verify(iid);
        assertEquals(true, out.get("valid"));
        assertEquals(3, out.get("entries"));
        assertNotNull(store.get(1).getPrevHash());
        assertEquals(store.get(0).getHash(), store.get(1).getPrevHash());
    }

    @Test
    void tamperingBreaksChain() {
        setup();
        UUID iid = UUID.randomUUID();
        service.append(iid, "a1", "FIRST", "ok");
        service.append(iid, "a1", "SECOND", "ok");
        store.get(0).setDetail("forged");
        var out = service.verify(iid);
        assertEquals(false, out.get("valid"));
        assertNotNull(out.get("brokenAt"));
    }

    @Test
    void emptyJournalIsValid() {
        setup();
        Map<String, Object> out = service.verify(UUID.randomUUID());
        assertEquals(true, out.get("valid"));
        assertEquals(0, out.get("entries"));
    }
}
