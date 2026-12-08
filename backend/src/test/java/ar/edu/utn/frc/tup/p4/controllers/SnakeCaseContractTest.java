package ar.edu.utn.frc.tup.p4.controllers;

import ar.edu.utn.frc.tup.p4.dtos.ErrorApi;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountPublicDetail;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseEconomySummaryResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementEntry;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementsPage;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.StudentEconomySummaryResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseEconomyTimelineResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyAccountsSummary;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyCoinsSummary;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyLivesSummary;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyItemsSummary;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyCohortsSummary;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyTimelinePoint;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.PlatformEconomySummaryResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountStateResponse;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldConfirmRequest;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldConfirmResponse;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCreateRequest;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCreateResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.ChestRewardRequest;
import ar.edu.utn.frc.tup.p4.dtos.coins.ChestRewardResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantAppliedEntry;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantConceptResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntriesPage;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntryResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantOrganizationPolicyResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantPolicyResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantVoidRequest;
import ar.edu.utn.frc.tup.p4.dtos.coins.CourseBalanceResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CourseBalancesPage;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantRequest;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantSkippedEntry;
import ar.edu.utn.frc.tup.p4.dtos.accounts.CourseCohortResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.CourseMembershipResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.RankingAccountSummary;
import ar.edu.utn.frc.tup.p4.dtos.accounts.RankingAccountPage;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AccountNow;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptEffect;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeEconomicOutcomeResponse;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeResponse;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReservationRequest;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReservationResponse;
import ar.edu.utn.frc.tup.p4.dtos.challenges.CoinsEffect;
import ar.edu.utn.frc.tup.p4.dtos.challenges.EngineAttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.EngineAttemptStatusRequest;
import ar.edu.utn.frc.tup.p4.dtos.challenges.EngineAttemptStatusResponse;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ItemEffectEntry;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ItemFilter;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ItemsEffect;
import ar.edu.utn.frc.tup.p4.dtos.challenges.LivesEffect;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.ActiveCoinHoldView;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.ActiveCoinHoldsResponse;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldStatusResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.AccountReconciliationFailure;
import ar.edu.utn.frc.tup.p4.dtos.coins.AccountReconciliationResult;
import ar.edu.utn.frc.tup.p4.dtos.coins.CohortReconciliationReport;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryView;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerHistoryPage;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionItem;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionRequest;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSummaryItem;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSummaryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.InventoryItemResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.InventoryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemHistoryEntryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemHistoryPageResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemMovementEntryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemMovementsPageResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.RejectedItemView;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ReservedItem;
import ar.edu.utn.frc.tup.p4.dtos.lifeholds.LifeHoldStatusResponse;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesAvailabilityResponse;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesCohortReconciliationReport;
import ar.edu.utn.frc.tup.p4.dtos.audit.AuditTrailEntryView;
import ar.edu.utn.frc.tup.p4.dtos.audit.AuditTrailPage;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesHistoryPage;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesLedgerEntryView;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationResult;
import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * HTTP bodies travel in snake_case: every multi-word component of a record that
 * goes in or out over HTTP declares @JsonProperty("snake_case"). The list is
 * explicit on purpose: dtos/ mixes HTTP records with Kafka payloads, which get
 * their snake_case from the shared mapper (contratos-kafka v8). A new HTTP record is
 * added here: no HTTP record of Accounting answers in camelCase any more.
 * Records have one spelling unless an inbound contract is explicitly
 * listed as transitional. The JSON actually written by MVC is checked in the
 * controller tests, not with a standalone ObjectMapper.
 */
class SnakeCaseContractTest {

    /** HTTP records that already travel in snake_case. */
    private static final List<Class<?>> HTTP_RECORDS = List.of(
            AccountStateResponse.class,
            ChestRewardRequest.class,
            ChestRewardResponse.class,
            CoinHoldCreateRequest.class,
            CoinHoldCreateResponse.class,
            CoinHoldConfirmRequest.class,
            CoinHoldConfirmResponse.class,
            CoinGrantRequest.class,
            CoinGrantResponse.class,
            CoinGrantAppliedEntry.class,
            CoinGrantSkippedEntry.class,
            CoinGrantPolicyResponse.class,
            CoinGrantOrganizationPolicyResponse.class,
            CoinGrantEntriesPage.class,
            CoinGrantEntryResponse.class,
            CoinGrantVoidRequest.class,
            CourseBalancesPage.class,
            CourseBalanceResponse.class,
            CoinGrantConceptResponse.class,
            RankingAccountSummary.class,
            RankingAccountPage.class,
            AccountPublicDetail.class,
            CourseEconomySummaryResponse.class,
            EconomyAccountsSummary.class,
            EconomyCoinsSummary.class,
            EconomyLivesSummary.class,
            EconomyItemsSummary.class,
            CourseMovementsPage.class,
            StudentEconomySummaryResponse.class,
            CourseMovementEntry.class,
            CourseEconomyTimelineResponse.class,
            EconomyTimelinePoint.class,
            PlatformEconomySummaryResponse.class,
            EconomyCohortsSummary.class,
            CourseCohortResponse.class,
            CourseMembershipResponse.class,
            InventoryResponse.class,
            InventoryItemResponse.class,
            EquipSummaryResponse.class,
            EquipSummaryItem.class,
            EquipSelectionRequest.class,
            EquipSelectionResponse.class,
            EquipSelectionItem.class,
            RejectedItemView.class,
            ItemHistoryPageResponse.class,
            ItemHistoryEntryResponse.class,
            ItemMovementsPageResponse.class,
            ItemMovementEntryResponse.class,
            LedgerHistoryPage.class,
            LedgerEntryView.class,
            LivesHistoryPage.class,
            LivesLedgerEntryView.class,
            AuditTrailPage.class,
            AuditTrailEntryView.class,
            CohortReconciliationReport.class,
            AccountReconciliationResult.class,
            AccountReconciliationFailure.class,
            LivesCohortReconciliationReport.class,
            LivesReconciliationResult.class,
            ChallengeLifeOutcomeResponse.class,
            ChallengeEconomicOutcomeResponse.class, LivesEffect.class, CoinsEffect.class,
            ItemEffectEntry.class, AccountNow.class, AttemptEffect.class, ItemsEffect.class,
            ChallengeReservationRequest.class,
            ItemFilter.class,
            ChallengeReservationResponse.class,
            ReservedItem.class,
            EngineAttemptStatusRequest.class,
            EngineAttemptStatusResponse.class,
            EngineAttemptStatus.class,
            ActiveCoinHoldsResponse.class,
            ActiveCoinHoldView.class,
            CoinHoldStatusResponse.class,
            LifeHoldStatusResponse.class,
            LivesAvailabilityResponse.class,
            ErrorApi.class,
            FieldErrorDetail.class);

    /** Courses DTOs also accept camelCase while the external contract is in transition. */
    private static final List<Class<?>> ALSO_ACCEPT_CAMEL_CASE = List.of(
            CourseCohortResponse.class, CourseMembershipResponse.class);

    /** Names that the automatic conversion does not produce: a one-letter word. */
    private static final Map<String, String> EXCEPTIONS = Map.of("neverLostALife", "never_lost_a_life");

    static Stream<Class<?>> httpRecords() {
        return HTTP_RECORDS.stream();
    }

    static Stream<Class<?>> recordsWithOneSpelling() {
        return HTTP_RECORDS.stream().filter(type -> !ALSO_ACCEPT_CAMEL_CASE.contains(type));
    }

    @ParameterizedTest
    @MethodSource("httpRecords")
    void everyMultiWordComponentDeclaresItsSnakeCaseName(Class<?> type) {
        assertTrue(type.isRecord(), type.getSimpleName() + " should be a record");
        List<String> wrong = new ArrayList<>();
        for (RecordComponent component : type.getRecordComponents()) {
            String expected = snakeCase(component.getName());
            JsonProperty property = component.getAccessor().getAnnotation(JsonProperty.class);
            String actual = property == null ? component.getName() : property.value();
            if (!expected.equals(actual)) {
                wrong.add(component.getName() + " -> " + actual + " (expected " + expected + ")");
            }
        }
        assertEquals(List.of(), wrong, type.getSimpleName() + " has components that are not snake_case");
    }

    @Test
    void transitionalInboundDtosStillAcceptCamelCase() {
        for (Class<?> type : ALSO_ACCEPT_CAMEL_CASE) {
            for (RecordComponent component : type.getRecordComponents()) {
                if (component.getName().equals(snakeCase(component.getName()))) {
                    continue;
                }
                JsonAlias alias = component.getAccessor().getAnnotation(JsonAlias.class);
                assertNotNull(alias, type.getSimpleName() + "." + component.getName() + " needs its camelCase alias");
                assertArrayEquals(new String[] {component.getName()}, alias.value());
            }
        }
    }

    @ParameterizedTest
    @MethodSource("recordsWithOneSpelling")
    void noRecordKeepsAnAliasOrASecondSpelling(Class<?> type) {
        List<String> extra = new ArrayList<>();
        for (RecordComponent component : type.getRecordComponents()) {
            if (component.getAccessor().isAnnotationPresent(JsonAlias.class)) {
                extra.add(component.getName() + " has a @JsonAlias");
            }
        }
        List<String> components = new ArrayList<>();
        for (RecordComponent component : type.getRecordComponents()) {
            components.add(component.getName());
        }
        for (Method method : type.getDeclaredMethods()) {
            if (method.isAnnotationPresent(JsonProperty.class) && !components.contains(method.getName())) {
                extra.add(method.getName() + " writes a second key");
            }
        }
        assertEquals(List.of(), extra, type.getSimpleName() + " keeps a second spelling");
    }

    @Test
    void theConversionSplitsEveryWord() {
        assertEquals("available_balance", snakeCase("availableBalance"));
        assertEquals("reversed_by_entry_id", snakeCase("reversedByEntryId"));
        assertEquals("is_active", snakeCase("isActive"));
        assertEquals("status", snakeCase("status"));
        assertEquals(HTTP_RECORDS.size(), HTTP_RECORDS.stream().distinct().count(), "a record is listed twice");
    }

    private static String snakeCase(String name) {
        return EXCEPTIONS.getOrDefault(name, name.replaceAll("(?<=[a-z0-9])([A-Z])", "_$1").toLowerCase());
    }
}
