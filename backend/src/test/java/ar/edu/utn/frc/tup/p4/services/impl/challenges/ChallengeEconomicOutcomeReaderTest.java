package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeEconomicOutcomeResponse;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeSettlementStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.EffectStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ItemEffectEntry;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeClosureType;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import ar.edu.utn.frc.tup.p4.exceptions.BusinessException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.dtos.inventory.AttemptItemTransition;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeLifeOutcomeService;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeSettlementService;
import ar.edu.utn.frc.tup.p4.services.coins.ChallengeCoinsQueryService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransitionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Unit tests of {@link ChallengeEconomicOutcomeReader}: statuses, coins, items. */
@SuppressWarnings("unchecked")
class ChallengeEconomicOutcomeReaderTest {

    private static final UUID ACCOUNT_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ITEM_ID = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final String ATTEMPT = "att-1";
    private static final String EVENT = "11111111-1111-1111-1111-111111111111";
    private static final String LATER_EVENT = "22222222-2222-2222-2222-222222222222";
    private static final AccountKey KEY = new AccountKey("stu-1", "crs-1");
    private static final LocalDateTime CUTOFF = LocalDateTime.parse("2026-10-20T14:57:53");
    private static final Instant NOW = Instant.parse("2026-11-12T20:00:00Z");

    private final AccountAccessService accounts = mock(AccountAccessService.class);
    private final ChallengeLifeOutcomeService lifeOutcomes = mock(ChallengeLifeOutcomeService.class);
    private final ChallengeSettlementService settlements = mock(ChallengeSettlementService.class);
    private final ChallengeCoinsQueryService coins = mock(ChallengeCoinsQueryService.class);
    private final InventoryItemTransitionService transitions = mock(InventoryItemTransitionService.class);
    private final ObjectProvider<Clock> clockProvider = mock(ObjectProvider.class);

    private ChallengeEconomicOutcomeReader reader;

    @BeforeEach
    void setUp() {
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(ACCOUNT_ID);
        when(account.getCurrentLives()).thenReturn(2);
        when(account.getReservedLives()).thenReturn(1);
        when(account.getTotalBalance()).thenReturn(new BigDecimal("120.00"));
        when(accounts.findByKey(KEY)).thenReturn(account);
        when(clockProvider.getIfAvailable(any())).thenReturn(Clock.fixed(NOW, ZoneOffset.UTC));
        when(transitions.findAttemptEffectTransitions(any(), anyString())).thenReturn(List.of());
        when(coins.sumNetAmount(any(), anyString())).thenReturn(BigDecimal.ZERO);
        reader = new ChallengeEconomicOutcomeReader(accounts, lifeOutcomes, settlements, coins, transitions,
                clockProvider, CUTOFF.toString());
    }

    @Test
    @DisplayName("a failed settled attempt with a lost life and coins is all confirmed")
    void settledAttemptIsConfirmed() {
        closureRow();
        when(lifeOutcomes.readSnapshot(ACCOUNT_ID, ATTEMPT)).thenReturn(settled(-1,
                ChallengeLifeOutcomeReason.LIFE_DEDUCTED));
        when(coins.sumNetAmount(ACCOUNT_ID, ATTEMPT)).thenReturn(new BigDecimal("12.50"));

        ChallengeEconomicOutcomeResponse response = reader.read(KEY, ATTEMPT);

        assertEquals(EffectStatus.CONFIRMED, response.attemptEffect().lives().status());
        assertEquals(-1, response.attemptEffect().lives().netLifeDelta());
        assertEquals(-1, response.attemptEffect().lives().initialLifeDelta());
        assertEquals(-1, response.attemptEffect().lives().lastLifeDelta());
        assertEquals(ChallengeLifeOutcomeReason.LIFE_DEDUCTED, response.attemptEffect().lives().lifeReason());
        assertEquals(new BigDecimal("12.50"), response.attemptEffect().coins().netAmount());
        assertEquals(EffectStatus.CONFIRMED, response.attemptEffect().items().status());
        assertEquals(1, response.outcomeVersion());
        assertEquals(0, response.resultRevision());
        assertEquals(NOW, response.accountNow().observedAt());
        assertEquals(2, response.accountNow().currentLives());
        assertEquals(1, response.accountNow().reservedLives());
        assertNull(response.accountNow().maxLives());
        assertEquals(new BigDecimal("120.00"), response.accountNow().totalBalance());
    }

    @Test
    @DisplayName("a confirmed zero of coins and lives is not pending or unknown")
    void confirmedZeroIsNotAbsence() {
        closureRow();
        when(lifeOutcomes.readSnapshot(ACCOUNT_ID, ATTEMPT)).thenReturn(settled(0,
                ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE));

        ChallengeEconomicOutcomeResponse response = reader.read(KEY, ATTEMPT);

        assertEquals(EffectStatus.CONFIRMED, response.attemptEffect().coins().status());
        assertEquals(0, BigDecimal.ZERO.compareTo(response.attemptEffect().coins().netAmount()));
        assertEquals(0, response.attemptEffect().lives().netLifeDelta());
        assertEquals(List.of(), response.attemptEffect().items().entries());
    }

    @Test
    @DisplayName("not settled: every block is pending, with null values and nothing read")
    void notSettledIsPending() {
        when(lifeOutcomes.readSnapshot(ACCOUNT_ID, ATTEMPT)).thenReturn(ChallengeLifeOutcomeSnapshot.notSettled());

        ChallengeEconomicOutcomeResponse response = reader.read(KEY, ATTEMPT);

        assertEquals(ChallengeLifeSettlementStatus.NOT_SETTLED, response.settlementStatus());
        assertEquals(EffectStatus.PENDING, response.attemptEffect().lives().status());
        assertEquals(EffectStatus.PENDING, response.attemptEffect().coins().status());
        assertEquals(EffectStatus.PENDING, response.attemptEffect().items().status());
        assertNull(response.attemptEffect().lives().netLifeDelta());
        assertNull(response.attemptEffect().coins().netAmount());
        assertNull(response.attemptEffect().items().entries());
        assertNull(response.resultRevision());
        assertNull(response.correlationId());
        verifyNoInteractions(settlements, coins, transitions);
    }

    @Test
    @DisplayName("unknown without a closure row: every block is unknown, never zero")
    void unknownWithoutClosureRowIsUnknown() {
        when(lifeOutcomes.readSnapshot(ACCOUNT_ID, ATTEMPT)).thenReturn(ChallengeLifeOutcomeSnapshot.unknown(
                null, false, null, null, null));
        when(settlements.findClosureDatetime(ACCOUNT_ID, ATTEMPT)).thenReturn(Optional.empty());

        ChallengeEconomicOutcomeResponse response = reader.read(KEY, ATTEMPT);

        assertEquals(EffectStatus.UNKNOWN, response.attemptEffect().lives().status());
        assertEquals(EffectStatus.UNKNOWN, response.attemptEffect().coins().status());
        assertEquals(EffectStatus.UNKNOWN, response.attemptEffect().items().status());
        assertNull(response.attemptEffect().coins().netAmount());
        assertNull(response.attemptEffect().items().entries());
        verifyNoInteractions(coins, transitions);
    }

    @Test
    @DisplayName("unknown lives with a closure row keep confirmed coins and items")
    void unknownLivesWithClosureRowKeepCoinsAndItems() {
        closureRow();
        when(lifeOutcomes.readSnapshot(ACCOUNT_ID, ATTEMPT)).thenReturn(ChallengeLifeOutcomeSnapshot.unknown(
                ChallengeClosureType.COMPLETED, true, 2, LATER_EVENT, EVENT));
        when(lifeOutcomes.hasOutcomeRow(ACCOUNT_ID, ATTEMPT)).thenReturn(true);
        when(coins.sumNetAmount(ACCOUNT_ID, ATTEMPT)).thenReturn(BigDecimal.ZERO);

        ChallengeEconomicOutcomeResponse response = reader.read(KEY, ATTEMPT);

        assertEquals(EffectStatus.UNKNOWN, response.attemptEffect().lives().status());
        assertNull(response.attemptEffect().lives().lastLifeDelta());
        assertEquals(EffectStatus.CONFIRMED, response.attemptEffect().coins().status());
        assertEquals(EffectStatus.CONFIRMED, response.attemptEffect().items().status());
        assertNull(response.outcomeVersion());
        assertEquals(2, response.resultRevision());
        assertEquals(LATER_EVENT, response.correlationId());
        assertTrue(response.reversed());
    }

    @Test
    @DisplayName("a historical reversal with no outcome row has no known correlation")
    void historicalReversalHasNoCorrelation() {
        closureRow();
        when(lifeOutcomes.readSnapshot(ACCOUNT_ID, ATTEMPT)).thenReturn(ChallengeLifeOutcomeSnapshot.unknown(
                ChallengeClosureType.COMPLETED, true, 2, LATER_EVENT, EVENT));
        when(lifeOutcomes.hasOutcomeRow(ACCOUNT_ID, ATTEMPT)).thenReturn(false);

        ChallengeEconomicOutcomeResponse response = reader.read(KEY, ATTEMPT);

        assertTrue(response.reversed());
        assertNull(response.correlationId());
        assertEquals(EVENT, response.initialCorrelationId());
        assertEquals(2, response.resultRevision());
    }

    @Test
    @DisplayName("a closure before the item evidence has unknown items, never an empty list")
    void closureBeforeItemEvidenceHasUnknownItems() {
        closureRowAt(CUTOFF.minusSeconds(1));
        when(lifeOutcomes.readSnapshot(ACCOUNT_ID, ATTEMPT)).thenReturn(settled(0,
                ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE));

        ChallengeEconomicOutcomeResponse response = reader.read(KEY, ATTEMPT);

        assertEquals(EffectStatus.UNKNOWN, response.attemptEffect().items().status());
        assertNull(response.attemptEffect().items().entries());
        assertEquals(EffectStatus.CONFIRMED, response.attemptEffect().coins().status());
        verifyNoInteractions(transitions);
    }

    @Test
    @DisplayName("a blank evidence setting uses the default instant, it does not fail")
    void blankEvidenceSettingUsesTheDefault() {
        for (String blank : new String[] {"", "   ", null}) {
            ChallengeEconomicOutcomeReader withBlank = new ChallengeEconomicOutcomeReader(accounts, lifeOutcomes,
                    settlements, coins, transitions, clockProvider, blank);
            when(lifeOutcomes.readSnapshot(ACCOUNT_ID, ATTEMPT)).thenReturn(settled(0,
                    ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE));

            closureRowAt(CUTOFF.minusSeconds(1));
            assertEquals(EffectStatus.UNKNOWN, withBlank.read(KEY, ATTEMPT).attemptEffect().items().status());

            closureRowAt(CUTOFF);
            assertEquals(EffectStatus.CONFIRMED, withBlank.read(KEY, ATTEMPT).attemptEffect().items().status());
        }
    }

    @Test
    @DisplayName("an evidence setting that is not an ISO date still fails")
    void evidenceSettingThatIsNotIsoFails() {
        assertThrows(java.time.format.DateTimeParseException.class, () -> new ChallengeEconomicOutcomeReader(
                accounts, lifeOutcomes, settlements, coins, transitions, clockProvider, "yesterday"));
    }

    @Test
    @DisplayName("a closure at the evidence instant has confirmed items")
    void closureFromItemEvidenceHasConfirmedItems() {
        closureRowAt(CUTOFF);
        when(lifeOutcomes.readSnapshot(ACCOUNT_ID, ATTEMPT)).thenReturn(settled(0,
                ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE));

        ChallengeEconomicOutcomeResponse response = reader.read(KEY, ATTEMPT);

        assertEquals(EffectStatus.CONFIRMED, response.attemptEffect().items().status());
        assertEquals(List.of(), response.attemptEffect().items().entries());
    }

    @Test
    @DisplayName("a direct reversal of the credit makes the coins unknown, the rest stays")
    void directCoinReversalMakesCoinsUnknown() {
        closureRow();
        when(lifeOutcomes.readSnapshot(ACCOUNT_ID, ATTEMPT)).thenReturn(settled(0,
                ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE));
        when(coins.hasReversal(ACCOUNT_ID, ATTEMPT)).thenReturn(true);

        ChallengeEconomicOutcomeResponse response = reader.read(KEY, ATTEMPT);

        assertEquals(EffectStatus.UNKNOWN, response.attemptEffect().coins().status());
        assertNull(response.attemptEffect().coins().netAmount());
        assertEquals(EffectStatus.CONFIRMED, response.attemptEffect().lives().status());
        assertEquals(EffectStatus.CONFIRMED, response.attemptEffect().items().status());
        assertEquals(0, response.resultRevision());
        assertEquals(EVENT, response.correlationId());
    }

    @Test
    @DisplayName("a reversal by Motor keeps the coins confirmed: the outcome row covers it")
    void reversalByMotorKeepsCoinsConfirmed() {
        closureRow();
        when(lifeOutcomes.readSnapshot(ACCOUNT_ID, ATTEMPT)).thenReturn(new ChallengeLifeOutcomeSnapshot(
                ChallengeLifeSettlementStatus.REVERSED, ChallengeClosureType.COMPLETED, true, 2, 0, LATER_EVENT,
                EVENT, 0, ChallengeLifeOutcomeReason.REVERSED_NO_LIFE_CHANGE, 0, 0,
                ChallengeLifeOutcomeReason.REVERSED_NO_LIFE_CHANGE));
        when(lifeOutcomes.hasOutcomeRow(ACCOUNT_ID, ATTEMPT)).thenReturn(true);
        when(coins.hasReversal(ACCOUNT_ID, ATTEMPT)).thenReturn(true);
        when(coins.sumNetAmount(ACCOUNT_ID, ATTEMPT)).thenReturn(BigDecimal.ZERO);

        ChallengeEconomicOutcomeResponse response = reader.read(KEY, ATTEMPT);

        assertEquals(EffectStatus.CONFIRMED, response.attemptEffect().coins().status());
        assertEquals(0, BigDecimal.ZERO.compareTo(response.attemptEffect().coins().netAmount()));
        assertEquals(LATER_EVENT, response.correlationId());
    }

    @Test
    @DisplayName("an aborted attempt before the item evidence keeps coins, items unknown")
    void abortedBeforeItemEvidenceHasUnknownItems() {
        closureRowAt(CUTOFF.minusDays(1));
        when(lifeOutcomes.readSnapshot(ACCOUNT_ID, ATTEMPT)).thenReturn(new ChallengeLifeOutcomeSnapshot(
                ChallengeLifeSettlementStatus.ABORTED, ChallengeClosureType.ABORTED, false, 1, 0, EVENT, EVENT,
                0, ChallengeLifeOutcomeReason.CHALLENGE_ABORTED, 0, 0,
                ChallengeLifeOutcomeReason.CHALLENGE_ABORTED));

        ChallengeEconomicOutcomeResponse response = reader.read(KEY, ATTEMPT);

        assertEquals(EffectStatus.CONFIRMED, response.attemptEffect().lives().status());
        assertEquals(EffectStatus.CONFIRMED, response.attemptEffect().coins().status());
        assertEquals(0, BigDecimal.ZERO.compareTo(response.attemptEffect().coins().netAmount()));
        assertEquals(EffectStatus.UNKNOWN, response.attemptEffect().items().status());
        assertNull(response.attemptEffect().items().entries());
    }

    @Test
    @DisplayName("a historical reversal with a coin reversal makes the coins unknown: either channel")
    void historicalReversalWithACoinReversalMakesCoinsUnknown() {
        closureRow();
        when(lifeOutcomes.readSnapshot(ACCOUNT_ID, ATTEMPT)).thenReturn(ChallengeLifeOutcomeSnapshot.unknown(
                ChallengeClosureType.COMPLETED, true, 0, LATER_EVENT, EVENT));
        when(lifeOutcomes.hasOutcomeRow(ACCOUNT_ID, ATTEMPT)).thenReturn(false);
        when(coins.hasReversal(ACCOUNT_ID, ATTEMPT)).thenReturn(true);

        ChallengeEconomicOutcomeResponse response = reader.read(KEY, ATTEMPT);

        assertEquals(EffectStatus.UNKNOWN, response.attemptEffect().coins().status());
        assertNull(response.attemptEffect().coins().netAmount());
        assertNull(response.correlationId());
        verify(coins, never()).sumNetAmount(any(), anyString());
    }

    @Test
    @DisplayName("a not reversed closure with no outcome row and a coin reversal has unknown coins (unchanged)")
    void notReversedClosureWithoutOutcomeRowAndCoinReversalHasUnknownCoins() {
        closureRow();
        when(lifeOutcomes.readSnapshot(ACCOUNT_ID, ATTEMPT)).thenReturn(settled(0,
                ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE));
        when(lifeOutcomes.hasOutcomeRow(ACCOUNT_ID, ATTEMPT)).thenReturn(false);
        when(coins.hasReversal(ACCOUNT_ID, ATTEMPT)).thenReturn(true);

        ChallengeEconomicOutcomeResponse response = reader.read(KEY, ATTEMPT);

        assertEquals(EffectStatus.UNKNOWN, response.attemptEffect().coins().status());
        assertNull(response.attemptEffect().coins().netAmount());
        assertEquals(EVENT, response.correlationId());
    }

    @Test
    @DisplayName("a historical reversal without any coin reversal keeps the coins confirmed")
    void historicalReversalWithoutCoinReversalKeepsCoins() {
        closureRow();
        when(lifeOutcomes.readSnapshot(ACCOUNT_ID, ATTEMPT)).thenReturn(ChallengeLifeOutcomeSnapshot.unknown(
                ChallengeClosureType.COMPLETED, true, 0, LATER_EVENT, EVENT));
        when(lifeOutcomes.hasOutcomeRow(ACCOUNT_ID, ATTEMPT)).thenReturn(false);
        when(coins.hasReversal(ACCOUNT_ID, ATTEMPT)).thenReturn(false);

        ChallengeEconomicOutcomeResponse response = reader.read(KEY, ATTEMPT);

        assertEquals(EffectStatus.CONFIRMED, response.attemptEffect().coins().status());
        assertNull(response.correlationId());
    }

    @Test
    @DisplayName("an aborted attempt with a closure row has no economic effect, confirmed")
    void abortedAttemptIsConfirmedWithoutEffect() {
        closureRow();
        when(lifeOutcomes.readSnapshot(ACCOUNT_ID, ATTEMPT)).thenReturn(new ChallengeLifeOutcomeSnapshot(
                ChallengeLifeSettlementStatus.ABORTED, ChallengeClosureType.ABORTED, false, 1, 0, EVENT, EVENT,
                0, ChallengeLifeOutcomeReason.CHALLENGE_ABORTED, 0, 0,
                ChallengeLifeOutcomeReason.CHALLENGE_ABORTED));

        ChallengeEconomicOutcomeResponse response = reader.read(KEY, ATTEMPT);

        assertEquals(EffectStatus.CONFIRMED, response.attemptEffect().coins().status());
        assertEquals(0, BigDecimal.ZERO.compareTo(response.attemptEffect().coins().netAmount()));
        assertEquals(EffectStatus.CONFIRMED, response.attemptEffect().items().status());
        assertEquals(List.of(), response.attemptEffect().items().entries());
    }

    @Test
    @DisplayName("items keep the order read, numbered from 1, in UTC, with the copy at purchase")
    void itemsAreNumberedInOrder() {
        closureRow();
        when(lifeOutcomes.readSnapshot(ACCOUNT_ID, ATTEMPT)).thenReturn(settled(0,
                ChallengeLifeOutcomeReason.SHIELD_APPLIED));
        Instant first = Instant.parse("2026-11-12T19:00:00Z");
        when(transitions.findAttemptEffectTransitions(ACCOUNT_ID, ATTEMPT)).thenReturn(List.of(
                transition(ItemTransitionType.RESOLVED, true, 1, null, first),
                transition(ItemTransitionType.CHARGE_RESTORED, false, 2, null, first.plusSeconds(300)),
                transition(ItemTransitionType.RECTIFICATION_SPENT, true, 1, 2, first.plusSeconds(540))));

        List<ItemEffectEntry> entries = reader.read(KEY, ATTEMPT).attemptEffect().items().entries();

        assertEquals(3, entries.size());
        assertEquals(1, entries.get(0).sequence());
        assertEquals(2, entries.get(1).sequence());
        assertEquals(3, entries.get(2).sequence());
        assertEquals(first, entries.get(0).occurredAt());
        assertEquals("RESOLVED", entries.get(0).transitionType());
        assertEquals("CHARGE_RESTORED", entries.get(1).transitionType());
        assertNull(entries.get(0).resultRevision());
        assertEquals(2, entries.get(2).resultRevision());
        assertEquals("Shield", entries.get(0).itemName());
        assertEquals(ITEM_ID.toString(), entries.get(0).itemInstanceId());
        assertEquals(2, entries.get(0).maxCharges());
        assertEquals(1, entries.get(0).remainingUsesAfter());
        assertTrue(entries.get(0).chargeSpent());
    }

    @Test
    @DisplayName("a missing account is not found and a blank attempt id is rejected")
    void missingAccountAndBadAttemptId() {
        AccountKey other = new AccountKey("nobody", "crs-1");
        when(accounts.findByKey(other)).thenThrow(new AccountNotFoundException("nobody", "crs-1"));

        assertThrows(AccountNotFoundException.class, () -> reader.read(other, ATTEMPT));
        assertThrows(BusinessException.class, () -> reader.read(KEY, " "));
        assertThrows(BusinessException.class, () -> reader.read(KEY, "x".repeat(37)));
        verifyNoInteractions(lifeOutcomes);
    }

    private void closureRow() {
        closureRowAt(CUTOFF.plusDays(10));
    }

    private void closureRowAt(LocalDateTime closedAt) {
        when(settlements.findClosureDatetime(ACCOUNT_ID, ATTEMPT)).thenReturn(Optional.of(closedAt));
    }

    private static ChallengeLifeOutcomeSnapshot settled(int delta, ChallengeLifeOutcomeReason reason) {
        return new ChallengeLifeOutcomeSnapshot(ChallengeLifeSettlementStatus.SETTLED,
                ChallengeClosureType.COMPLETED, false, 1, 0, EVENT, EVENT, delta, reason, delta, delta, reason);
    }

    private static AttemptItemTransition transition(ItemTransitionType type, boolean spent, int remaining,
                                                    Integer revision, Instant at) {
        return new AttemptItemTransition(ITEM_ID, type, spent, remaining, revision, at, "Shield", "SHIELD",
                "ABSORB_FAILURE", 1, "gold", 2);
    }
}
