package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeAttemptCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeLiquidationMetrics.Result;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryLateClosureService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeResolution;
import ar.edu.utn.frc.tup.p4.services.lives.LifeCreditService;
import ar.edu.utn.frc.tup.p4.services.lives.RecoveryCreditResult;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Audit lines that the settlement of a closure writes about what Motor sent
 * and did not use: flags that are not booleans and amounts of coins that are
 * ignored. They only audit: the settlement ends as it always did.
 */
class ChallengeAttemptSettlerAuditTest {

    private static final String EVENT_ID = "123e4567-e89b-12d3-a456-426614174000";
    private static final String PRODUCER = "tema-03-challenges-service";
    private static final String ATTEMPT = "chl-1";
    private static final String ACTION = "CHALLENGE_FLAG_MISMATCH";

    private final UUID accountId = UUID.randomUUID();
    private final CoinsCreditService coinsCreditService = mock(CoinsCreditService.class);
    private final LifeHoldTransactionService lifeHoldTransactionService = mock(LifeHoldTransactionService.class);
    private final InventoryItemService inventoryItemService = mock(InventoryItemService.class);
    private final LifeCreditService lifeCreditService = mock(LifeCreditService.class);
    private final AuditLogger auditLogger = new AuditLogger();

    private ChallengeAttemptSettler settler;

    @BeforeEach
    void setUp() {
        when(lifeHoldTransactionService.resolveLifeHold(any(), any(), any(), any()))
                .thenReturn(mock(LifeHoldEntity.class));
        when(lifeCreditService.applyRecoveryCredit(any(), any(), any()))
                .thenReturn(RecoveryCreditResult.applied(mock(LivesLedgerEntryEntity.class), 0, 3));
        settler = new ChallengeAttemptSettler(coinsCreditService, lifeHoldTransactionService,
                inventoryItemService, lifeCreditService, new ChallengeFlagAuditor(auditLogger), auditLogger,
                mock(InventoryLateClosureService.class));
    }

    // addLive is the one Motor sends for a recovery that was approved, so no flag mismatch gets in the way.
    private static ChallengeAttemptCommand command(ChallengeType type, AttemptStatus verdict, String coins,
                                                   List<String> unreadableFlags) {
        boolean addLife = type == ChallengeType.LIVES && verdict == AttemptStatus.APPROVED;
        return new ChallengeAttemptCommand(EVENT_ID, PRODUCER, "stu-1", "crs-1", ATTEMPT, type, verdict,
                new BigDecimal(coins), true, List.of(), addLife, unreadableFlags, BigDecimal.ZERO, false);
    }

    private List<String> settle(ChallengeAttemptCommand command) {
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            settler.settleWithOutcome(command, accountId);
            return audit.lines(ACTION);
        }
    }

    private void withLifeHold() {
        when(lifeHoldTransactionService.findLifeHold(accountId, ATTEMPT))
                .thenReturn(Optional.of(mock(LifeHoldEntity.class)));
    }

    private void assertMismatch(String line, String reason) {
        Map<String, String> fields = AuditLogCapture.fields(line);
        assertThat(fields).containsEntry("result", "SUCCESS")
                .containsEntry("actorType", "SERVICE")
                .containsEntry("actor", PRODUCER)
                .containsEntry("accountId", accountId.toString())
                .containsEntry("reference", ATTEMPT)
                .containsEntry("reason", reason)
                .containsEntry("eventId", EVENT_ID);
    }

    // ---- flags that are not booleans ---------------------------------------------------------

    @Test
    @DisplayName("Una bandera mal tipada deja una línea con su motivo y la liquidación se aplica igual")
    void anUnreadableFlagIsAuditedAndTheSettlementGoesOn() {
        List<String> lines = settle(command(ChallengeType.NORMAL, AttemptStatus.APPROVED, "100.00",
                List.of("add_live")));

        assertThat(lines).singleElement().satisfies(line -> assertMismatch(line, "ADD_LIVE_NOT_BOOLEAN"));
        verify(coinsCreditService).applyChallengeCredit(EVENT_ID, accountId, ATTEMPT, new BigDecimal("100.00"));
    }

    @Test
    @DisplayName("Las dos banderas mal tipadas dejan una línea cada una, en orden")
    void bothUnreadableFlagsAreAuditedOnePerFlag() {
        List<String> lines = settle(command(ChallengeType.NORMAL, AttemptStatus.APPROVED, "100.00",
                List.of("subtract_live", "add_live")));

        assertThat(lines).hasSize(2);
        assertMismatch(lines.get(0), "SUBTRACT_LIVE_NOT_BOOLEAN");
        assertMismatch(lines.get(1), "ADD_LIVE_NOT_BOOLEAN");
    }

    @Test
    @DisplayName("Sin banderas mal tipadas no queda ninguna línea")
    void noUnreadableFlagsLeaveNoLine() {
        assertThat(settle(command(ChallengeType.NORMAL, AttemptStatus.APPROVED, "100.00", List.of()))).isEmpty();
    }

    @Test
    @DisplayName("Una bandera mal tipada en una recuperación (LIVES) también se audita y la vida se acredita")
    void anUnreadableFlagIsAuditedInARecoveryToo() {
        List<String> lines = settle(command(ChallengeType.LIVES, AttemptStatus.APPROVED, "0",
                List.of("subtract_live")));

        assertThat(lines).singleElement().satisfies(line -> assertMismatch(line, "SUBTRACT_LIVE_NOT_BOOLEAN"));
        verify(lifeCreditService).applyRecoveryCredit(EVENT_ID, accountId, ATTEMPT);
    }

    // ---- a positive amount in a disapproved attempt ------------------------------------------

    @ParameterizedTest(name = "{0} desaprobado sin hold")
    @EnumSource(value = ChallengeType.class, names = {"NORMAL", "LLM"})
    @DisplayName("Un desaprobado con monedas deja una línea con el monto y no acredita nada")
    void aDisapprovedAttemptWithCoinsAuditsTheIgnoredAmount(ChallengeType type) {
        List<String> lines = settle(command(type, AttemptStatus.DISAPPROVE, "50", List.of()));

        assertThat(lines).singleElement().satisfies(line -> {
            assertMismatch(line, "COINS_IGNORED_IN_DISAPPROVE");
            assertThat(AuditLogCapture.fields(line)).containsEntry("coins", "50");
        });
        verifyNoInteractions(coinsCreditService);
    }

    @Test
    @DisplayName("Con hold y sin escudo la vida se pierde como siempre y queda la línea del monto")
    void withAHoldTheLifeIsStillLostAndTheAmountIsAudited() {
        withLifeHold();

        List<String> lines = settle(command(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, "50.00", List.of()));

        assertThat(lines).singleElement().satisfies(line -> {
            assertMismatch(line, "COINS_IGNORED_IN_DISAPPROVE");
            assertThat(AuditLogCapture.fields(line)).containsEntry("coins", "50.00");
        });
        verify(lifeHoldTransactionService).resolveLifeHold(EVENT_ID, accountId, ATTEMPT,
                LifeResolution.CHALLENGE_FAILED);
        verifyNoInteractions(coinsCreditService);
    }

    @Test
    @DisplayName("Con hold y escudo la vida se conserva (SHIELD_APPLIED) y queda la línea del monto")
    void withAHoldAndAShieldTheLifeIsKeptAndTheAmountIsAudited() {
        withLifeHold();
        UUID shield = UUID.randomUUID();
        ChallengeAttemptCommand withShield = new ChallengeAttemptCommand(EVENT_ID, PRODUCER, "stu-1", "crs-1",
                ATTEMPT, ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, new BigDecimal("50"), false,
                List.of(shield), false, List.of(), BigDecimal.ZERO, false);
        when(inventoryItemService.anyIsShield(accountId, ATTEMPT, List.of(shield))).thenReturn(true);

        List<String> lines = settle(withShield);

        assertThat(lines).singleElement().satisfies(line -> assertMismatch(line, "COINS_IGNORED_IN_DISAPPROVE"));
        verify(lifeHoldTransactionService).resolveLifeHold(EVENT_ID, accountId, ATTEMPT,
                LifeResolution.SHIELD_APPLIED);
        verifyNoInteractions(coinsCreditService);
    }

    @Test
    @DisplayName("Un desaprobado con monto cero no deja línea")
    void aDisapprovedAttemptWithZeroCoinsLeavesNoLine() {
        assertThat(settle(command(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, "0", List.of()))).isEmpty();
        assertThat(settle(command(ChallengeType.LLM, AttemptStatus.DISAPPROVE, "0.00", List.of()))).isEmpty();
    }

    @Test
    @DisplayName("Un desaprobado con monto negativo no deja línea: solo un monto positivo se audita")
    void aDisapprovedAttemptWithANegativeAmountLeavesNoLine() {
        assertThat(settle(command(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, "-5", List.of()))).isEmpty();
    }

    @Test
    @DisplayName("Sin lista de banderas ilegibles (null) el comando no falla y no deja línea")
    void aNullListOfUnreadableFlagsIsEmpty() {
        assertThat(settle(command(ChallengeType.NORMAL, AttemptStatus.APPROVED, "100.00", null))).isEmpty();
    }

    @Test
    @DisplayName("Un aprobado con monedas no deja la línea del monto ignorado")
    void anApprovedAttemptWithCoinsLeavesNoIgnoredAmountLine() {
        assertThat(settle(command(ChallengeType.NORMAL, AttemptStatus.APPROVED, "100.00", List.of()))).isEmpty();
    }

    // ---- an amount in an approved LLM --------------------------------------------------------

    @ParameterizedTest(name = "LLM aprobado con coins = {0}")
    @ValueSource(strings = {"100.00", "-5.00"})
    @DisplayName("Un LLM aprobado con un monto, positivo o negativo, no acredita y deja una línea con el monto")
    void anApprovedLlmWithAnAmountAuditsItAndCreditsNothing(String coins) {
        List<String> lines = settle(command(ChallengeType.LLM, AttemptStatus.APPROVED, coins, List.of()));

        assertThat(lines).singleElement().satisfies(line -> {
            assertMismatch(line, "COINS_IGNORED_IN_LLM");
            assertThat(AuditLogCapture.fields(line)).containsEntry("coins", coins);
        });
        verifyNoInteractions(coinsCreditService);
    }

    @ParameterizedTest(name = "LLM aprobado con coins = {0}")
    @ValueSource(strings = {"0", "0.00"})
    @DisplayName("Un LLM aprobado con 0 es el caso normal: no acredita y no deja línea")
    void anApprovedLlmWithZeroCoinsLeavesNoLine(String coins) {
        assertThat(settle(command(ChallengeType.LLM, AttemptStatus.APPROVED, coins, List.of()))).isEmpty();
        verifyNoInteractions(coinsCreditService);
    }

    // ---- a positive amount in a recovery (LIVES) ---------------------------------------------

    @ParameterizedTest(name = "LIVES {0} con monedas")
    @EnumSource(AttemptStatus.class)
    @DisplayName("Una recuperación con monedas deja su propia línea y nunca las acredita")
    void aRecoveryWithCoinsAuditsTheIgnoredAmountAndCreditsNone(AttemptStatus verdict) {
        List<String> lines = settle(command(ChallengeType.LIVES, verdict, "5", List.of()));

        assertThat(lines).singleElement().satisfies(line -> {
            assertMismatch(line, "COINS_IGNORED_IN_LIVES");
            assertThat(AuditLogCapture.fields(line)).containsEntry("coins", "5");
        });
        verifyNoInteractions(coinsCreditService);
    }

    @Test
    @DisplayName("Una recuperación sin monedas no deja línea del monto")
    void aRecoveryWithoutCoinsLeavesNoLine() {
        assertThat(settle(command(ChallengeType.LIVES, AttemptStatus.APPROVED, "0", List.of()))).isEmpty();
    }

    @Test
    @DisplayName("Una recuperación aprobada con monedas igual acredita la vida")
    void anApprovedRecoveryWithCoinsStillCreditsTheLife() {
        settle(command(ChallengeType.LIVES, AttemptStatus.APPROVED, "5", List.of()));

        verify(lifeCreditService).applyRecoveryCredit(EVENT_ID, accountId, ATTEMPT);
        verifyNoInteractions(coinsCreditService);
    }

    // ---- HOLD-01 (#515): a recovery never reserves -------------------------------------------

    @ParameterizedTest(name = "LIVES {0} con hold")
    @EnumSource(AttemptStatus.class)
    @DisplayName("Una recuperación con hold lo libera, audita LIVES_WITH_LIFE_AT_STAKE y se liquida igual")
    void aRecoveryWithAHoldReleasesItAndAuditsIt(AttemptStatus verdict) {
        LifeHoldEntity hold = mock(LifeHoldEntity.class);
        when(hold.isPending()).thenReturn(true);
        when(lifeHoldTransactionService.findLifeHold(accountId, ATTEMPT)).thenReturn(Optional.of(hold));

        List<String> lines = settle(command(ChallengeType.LIVES, verdict, "0", List.of()));

        assertThat(lines).hasSize(1);
        assertMismatch(lines.get(0), "LIVES_WITH_LIFE_AT_STAKE");
        verify(lifeHoldTransactionService).resolveLifeHold(EVENT_ID, accountId, ATTEMPT,
                LifeResolution.CHALLENGE_APPROVED);
        verify(inventoryItemService).releaseReservedItemsForChallenge(accountId, ATTEMPT);
    }

    @Test
    @DisplayName("Una recuperación con ítems reservados y sin hold los libera y lo audita")
    void aRecoveryWithReservedItemsReleasesThemAndAuditsIt() {
        when(inventoryItemService.releaseReservedItemsForChallenge(accountId, ATTEMPT))
                .thenReturn(List.of(UUID.randomUUID()));

        List<String> lines = settle(command(ChallengeType.LIVES, AttemptStatus.APPROVED, "0", List.of()));

        assertThat(lines).hasSize(1);
        assertMismatch(lines.get(0), "LIVES_WITH_LIFE_AT_STAKE");
        verify(lifeHoldTransactionService, never()).resolveLifeHold(any(), any(), any(), any());
    }

    @Test
    @DisplayName("Una recuperación con un hold que ya no está PENDING no lo resuelve ni rechaza")
    void aRecoveryWithAHoldThatIsNotPendingDoesNotResolveIt() {
        withLifeHold();

        List<String> lines = settle(command(ChallengeType.LIVES, AttemptStatus.APPROVED, "0", List.of()));

        assertThat(lines).hasSize(1);
        verify(lifeHoldTransactionService, never()).resolveLifeHold(any(), any(), any(), any());
    }

    @Test
    @DisplayName("Una recuperación sin hold ni ítems no deja LIVES_WITH_LIFE_AT_STAKE")
    void aRecoveryWithoutReservationsLeavesNoLine() {
        assertThat(settle(command(ChallengeType.LIVES, AttemptStatus.APPROVED, "0", List.of()))).isEmpty();
    }

    // ---- the recovery audit: credited, or already at the maximum -----------------------------

    @Test
    @DisplayName("Una recuperación que acredita deja LIFE_RECOVERY_CREDITED y no la del máximo")
    void aCreditedRecoveryAuditsLifeRecoveryCreditedOnly() {
        ChallengeAttemptCommand command = command(ChallengeType.LIVES, AttemptStatus.APPROVED, "0", List.of());
        Result result;
        List<String> credited;
        List<String> atMaximum;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            result = settler.settleWithOutcome(command, accountId).result();
            credited = audit.lines("LIFE_RECOVERY_CREDITED");
            atMaximum = audit.lines("LIFE_RECOVERY_AT_MAXIMUM");
        }

        assertEquals(Result.RECOVERED, result);
        assertThat(credited).hasSize(1);
        assertThat(atMaximum).isEmpty();
    }

    @Test
    @DisplayName("Una recuperación sin crédito deja LIFE_RECOVERY_AT_MAXIMUM con las vidas y el máximo")
    void anUncreditedRecoveryAuditsLifeRecoveryAtMaximum() {
        when(lifeCreditService.applyRecoveryCredit(any(), any(), any()))
                .thenReturn(RecoveryCreditResult.atMaximum(3, 3));
        ChallengeAttemptCommand command = command(ChallengeType.LIVES, AttemptStatus.APPROVED, "0", List.of());
        Result result;
        List<String> credited;
        List<String> atMaximum;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            result = settler.settleWithOutcome(command, accountId).result();
            credited = audit.lines("LIFE_RECOVERY_CREDITED");
            atMaximum = audit.lines("LIFE_RECOVERY_AT_MAXIMUM");
        }

        assertEquals(Result.RECOVERED, result);
        assertThat(credited).isEmpty();
        assertThat(atMaximum).hasSize(1);
        Map<String, String> fields = AuditLogCapture.fields(atMaximum.get(0));
        assertEquals("SUCCESS", fields.get("result"));
        assertEquals(ATTEMPT, fields.get("reference"));
        assertEquals(accountId.toString(), fields.get("accountId"));
        assertEquals(EVENT_ID, fields.get("eventId"));
        assertEquals("3", fields.get("currentLives"));
        assertEquals("3", fields.get("maxLives"));
    }

    // ---- bonuses of the closure (#585) ---------------------------------------------------------

    private static ChallengeAttemptCommand withBonuses(String coins, String bonus, boolean unreadable) {
        return new ChallengeAttemptCommand(EVENT_ID, PRODUCER, "stu-1", "crs-1", ATTEMPT, ChallengeType.NORMAL,
                AttemptStatus.APPROVED, new BigDecimal(coins), false, List.of(), false, List.of(),
                new BigDecimal(bonus), unreadable);
    }

    @Test
    @DisplayName("Con bonos que son parte del total, el crédito se parte y no queda ninguna línea")
    void bonusesThatFitSplitTheCreditWithoutALine() {
        assertThat(settle(withBonuses("214.00", "114.00", false))).isEmpty();

        verify(coinsCreditService).applyChallengeCredit(EVENT_ID, accountId, ATTEMPT, new BigDecimal("214.00"),
                new BigDecimal("114.00"));
    }

    @Test
    @DisplayName("Bonos mayores que las monedas: se acredita todo como antes y queda una línea")
    void bonusesAboveTheCoinsAreAuditedAndCreditedAsBefore() {
        List<String> lines = settle(withBonuses("100.00", "100.01", false));

        assertThat(lines).singleElement().satisfies(line -> assertMismatch(line, "BONUSES_EXCEED_COINS"));
        verify(coinsCreditService).applyChallengeCredit(EVENT_ID, accountId, ATTEMPT, new BigDecimal("100.00"));
        verify(coinsCreditService, never()).applyChallengeCredit(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("Bonos ilegibles: se acredita todo como antes y queda una línea")
    void unreadableBonusesAreAuditedAndCreditedAsBefore() {
        List<String> lines = settle(withBonuses("100.00", "0", true));

        assertThat(lines).singleElement().satisfies(line -> assertMismatch(line, "BONUSES_NOT_READABLE"));
        verify(coinsCreditService).applyChallengeCredit(EVENT_ID, accountId, ATTEMPT, new BigDecimal("100.00"));
    }

    @Test
    @DisplayName("Sin bonos el crédito es el de siempre")
    void withoutBonusesTheCreditIsTheUsualOne() {
        assertThat(settle(withBonuses("100.00", "0", false))).isEmpty();

        verify(coinsCreditService).applyChallengeCredit(EVENT_ID, accountId, ATTEMPT, new BigDecimal("100.00"));
        verify(coinsCreditService, never()).applyChallengeCredit(any(), any(), any(), any(), any());
    }
}
