package ar.edu.utn.frc.tup.p4.coins.history;

import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryView;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerHistoryQuery;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.impl.coins.LedgerQueryServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Page assembly and repository delegation of the read service. */
@ExtendWith(MockitoExtension.class)
class LedgerQueryServiceTest {

    private static final UUID ACCOUNT = UUID.fromString("6a4f2127-4dc1-4f8d-b2a6-3f0ff3a5d1a2");

    @Mock
    private CoinsLedgerRepository repository;

    @InjectMocks
    private LedgerQueryServiceImpl service;

    @Test
    void delegatesPagingToRepositoryAndCountsTotal() {
        UUID entryId = UUID.randomUUID();
        LedgerEntryView row = new LedgerEntryView(entryId, new BigDecimal("20.00"), new BigDecimal("120.00"),
                CoinMovementType.CHALLENGE_CREDIT, "ch-9", "challenge credit",
                Instant.parse("2026-09-10T15:00:00Z"), null, null);
        LedgerHistoryQuery query = new LedgerHistoryQuery(1, 20, null, null);
        when(repository.findAccountPage(ACCOUNT, null, null, 1, 20)).thenReturn(List.of(row));
        when(repository.countAccountEntries(ACCOUNT, null, null)).thenReturn(41L);

        Page<LedgerEntryView> page = service.getLedgerForAccount(ACCOUNT, query);

        assertEquals(1, page.getContent().size());
        assertEquals(41L, page.getTotalElements());
        assertEquals(3, page.getTotalPages());
        assertEquals(1, page.getNumber());
        verify(repository).findAccountPage(ACCOUNT, null, null, 1, 20);
        verify(repository).countAccountEntries(ACCOUNT, null, null);
    }

    @Test
    void forwardsTheTimeWindowFilter() {
        Instant from = Instant.parse("2026-09-01T00:00:00Z");
        Instant to = Instant.parse("2026-09-30T00:00:00Z");
        LedgerHistoryQuery query = new LedgerHistoryQuery(0, 20, from, to);
        when(repository.findAccountPage(eq(ACCOUNT), eq(from), eq(to), eq(0), eq(20))).thenReturn(List.of());
        when(repository.countAccountEntries(eq(ACCOUNT), eq(from), eq(to))).thenReturn(0L);

        Page<LedgerEntryView> page = service.getLedgerForAccount(ACCOUNT, query);

        assertEquals(0L, page.getTotalElements());
        assertEquals(0, page.getTotalPages());
        verify(repository).findAccountPage(ACCOUNT, from, to, 0, 20);
        verify(repository).countAccountEntries(ACCOUNT, from, to);
    }

    @Test
    void preservesReversalRelationshipProjection() {
        UUID original = UUID.randomUUID();
        UUID reversal = UUID.randomUUID();
        LedgerEntryView row = new LedgerEntryView(original, new BigDecimal("25.00"), new BigDecimal("100.00"),
                CoinMovementType.CHALLENGE_CREDIT, "ch-1", "to revert",
                Instant.parse("2026-09-01T10:00:00Z"), null, reversal);
        when(repository.findAccountPage(any(), any(), any(), any(int.class), any(int.class)))
                .thenReturn(List.of(row));
        when(repository.countAccountEntries(any(), any(), any())).thenReturn(1L);

        Page<LedgerEntryView> page = service.getLedgerForAccount(ACCOUNT, new LedgerHistoryQuery(0, 20, null, null));

        assertEquals(reversal, page.getContent().get(0).reversedByEntryId());
        assertEquals(null, page.getContent().get(0).reversionOfId());
    }
}