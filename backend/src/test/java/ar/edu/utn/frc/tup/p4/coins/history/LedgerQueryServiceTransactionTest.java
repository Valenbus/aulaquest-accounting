package ar.edu.utn.frc.tup.p4.coins.history;

import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerHistoryQuery;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerQueryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * B13 of the 2026-11-04 audit: the page of the coins history and its total
 * are read in one read-only transaction, as lives, audit and items do. Read
 * apart, each in autocommit, a credit between the two reads leaves
 * total_elements and total_pages out of step with content.
 */
@SpringBootTest(properties = "app.coins.history.enabled=true")
class LedgerQueryServiceTransactionTest {

    private static final UUID ACCOUNT = UUID.fromString("6a4f2127-4dc1-4f8d-b2a6-3f0ff3a5d1a2");

    @MockitoBean
    private CoinsLedgerRepository repository;

    @Autowired
    private LedgerQueryService service;

    @Test
    void thePageAndItsTotalAreReadInTheSameReadOnlyTransaction() {
        List<Map<Object, Object>> resources = new ArrayList<>();
        List<Boolean> active = new ArrayList<>();
        List<Boolean> readOnly = new ArrayList<>();
        when(repository.findAccountPage(eq(ACCOUNT), any(), any(), anyInt(), anyInt())).thenAnswer(call -> {
            record(resources, active, readOnly);
            return List.of();
        });
        when(repository.countAccountEntries(eq(ACCOUNT), any(), any())).thenAnswer(call -> {
            record(resources, active, readOnly);
            return 0L;
        });

        service.getLedgerForAccount(ACCOUNT, new LedgerHistoryQuery(0, 20, null, null));

        assertEquals(List.of(true, true), active, "both reads run inside a transaction");
        assertEquals(List.of(true, true), readOnly, "the transaction is read-only");
        assertFalse(resources.get(0).isEmpty(), "the transaction holds its connection");
        resources.get(0).forEach((key, holder) -> assertSame(holder, resources.get(1).get(key),
                "the page and the total share the transaction's resources"));
        assertTrue(resources.get(1).keySet().containsAll(resources.get(0).keySet()));
    }

    private static void record(List<Map<Object, Object>> resources, List<Boolean> active, List<Boolean> readOnly) {
        resources.add(Map.copyOf(TransactionSynchronizationManager.getResourceMap()));
        active.add(TransactionSynchronizationManager.isActualTransactionActive());
        readOnly.add(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
    }
}
