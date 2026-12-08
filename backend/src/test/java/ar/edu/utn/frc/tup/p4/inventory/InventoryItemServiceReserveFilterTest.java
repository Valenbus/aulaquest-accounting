package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.EquippedItem;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ReservedItem;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryItemServiceImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemSelectionFilter;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Which equipped items {@code reserveApplicableItemsForChallenge} hands to
 * {@code reserveItemsForChallenge} for each combination of the teacher's item
 * filter (issue #188). The reading of the inventory and the reservation itself
 * are stubbed on a spy: only the selection is under test.
 */
@ExtendWith(MockitoExtension.class)
class InventoryItemServiceReserveFilterTest {

    private static final String CHALLENGE = "chl-1";
    private static final String PRACTICAL = "PRACTICAL";
    private static final String SHIELD = "ABSORB_FAILURE";
    private static final String XP = "BOOST_XP";
    private static final String COINS = "BOOST_COINS";
    private static final Instant T0 = Instant.parse("2026-10-01T10:00:00Z");

    @Mock
    private InventoryItemRepository itemRepository;
    @Mock
    private InventoryAccountPort accountPort;
    @Mock
    private OutboxEventPort outboxPort;
    @Mock
    private ObjectMapper objectMapper;

    @Spy
    @InjectMocks
    private InventoryItemServiceImpl service;

    private final UUID accountId = UUID.randomUUID();

    // ---- without a filter ------------------------------------------------------------------

    @Test
    void withoutAFilterEveryApplicableItemIsReserved() {
        EquippedItem shield = item(1, SHIELD, T0, 1, ApplicableChallengeScope.ALL);
        EquippedItem boost = item(2, COINS, T0, 1, ApplicableChallengeScope.ALL);
        equipped(shield, boost);

        reserve(ItemSelectionFilter.none());

        assertThat(reservedIds()).containsExactlyInAnyOrder(shield.itemInstanceId(), boost.itemInstanceId());
    }

    @Test
    void theScopeStillExcludesWhatDoesNotApplyEvenWithAFilterThatAllowsEverything() {
        EquippedItem practical = item(1, SHIELD, T0, 1, ApplicableChallengeScope.PRACTICAL_ONLY);
        EquippedItem theoretical = item(2, SHIELD, T0, 1, ApplicableChallengeScope.THEORETICAL_ONLY);
        EquippedItem notForExams = notForExams(3, XP, T0, EquipmentRow.PRACTICAL);
        equipped(practical, theoretical, notForExams);

        reserve(new ItemSelectionFilter(true, List.of(), null), true);

        assertThat(reservedIds()).containsExactly(practical.itemInstanceId());
    }

    // ---- row of the backpack ---------------------------------------------------------------

    @Test
    void anItemEquippedInTheoreticalIsNotReservedInAPracticalChallenge() {
        EquippedItem theoretical = inRow(1, SHIELD, T0, 1, EquipmentRow.THEORETICAL);
        EquippedItem practical = inRow(2, COINS, T0, 1, EquipmentRow.PRACTICAL);
        equipped(theoretical, practical);

        reserve(ItemSelectionFilter.none());

        assertThat(reservedIds()).containsExactly(practical.itemInstanceId());
    }

    @Test
    void eachChallengeTypeReservesOnlyTheItemsOfItsRow() {
        // Distinct effects, and the item of the row that must NOT enter is the
        // oldest: a broken row filter would reserve it and fail the test.
        EquippedItem theoretical = inRow(1, SHIELD, T0.plusSeconds(60), 1, EquipmentRow.THEORETICAL);
        EquippedItem practical = inRow(2, COINS, T0, 1, EquipmentRow.PRACTICAL);
        equipped(theoretical, practical);

        service.reserveApplicableItemsForChallenge(accountId, CHALLENGE, "THEORETICAL", ItemSelectionFilter.none(),
                false);
        assertThat(reservedIds()).containsExactly(theoretical.itemInstanceId());

        reserve(ItemSelectionFilter.none());
        assertThat(reservedIds()).containsExactly(practical.itemInstanceId());
    }

    @Test
    void theSameEffectInAnotherRowDoesNotTakeThePlaceOfTheItemOfThisRow() {
        EquippedItem olderInTheoretical = inRow(1, SHIELD, T0, 1, EquipmentRow.THEORETICAL);
        EquippedItem newerInPractical = inRow(2, SHIELD, T0.plusSeconds(60), 1, EquipmentRow.PRACTICAL);
        equipped(olderInTheoretical, newerInPractical);

        reserve(ItemSelectionFilter.none());

        assertThat(reservedIds()).containsExactly(newerInPractical.itemInstanceId());
    }

    @Test
    void anAllChallengesItemEntersPracticalAndTheoreticalChallenges() {
        EquippedItem allChallenges = inRow(1, COINS, T0, 1, EquipmentRow.ALL_CHALLENGES);
        equipped(allChallenges);

        reserve(ItemSelectionFilter.none(), false);
        assertThat(reservedIds()).containsExactly(allChallenges.itemInstanceId());
        service.reserveApplicableItemsForChallenge(accountId, CHALLENGE, "THEORETICAL", ItemSelectionFilter.none(),
                false);
        assertThat(reservedIds()).containsExactly(allChallenges.itemInstanceId());
    }

    @Test
    void anAllChallengesItemNotUsableInExamsStaysOutOfAnExam() {
        EquippedItem notForExams = notForExams(1, COINS, T0, EquipmentRow.ALL_CHALLENGES);
        EquippedItem forExams = inRow(2, XP, T0, 1, EquipmentRow.ALL_CHALLENGES);
        equipped(notForExams, forExams);

        reserve(ItemSelectionFilter.none(), true);

        assertThat(reservedIds()).containsExactly(forExams.itemInstanceId());
    }

    @Test
    void oneItemPerEffectAppliesAcrossTheRowOfTheChallengeAndAllChallenges() {
        // Both rows enter a practical challenge: the same effect in both competes
        // as one set (two multipliers never enter together), and the oldest wins.
        EquippedItem olderAllChallenges = inRow(1, SHIELD, T0, 1, EquipmentRow.ALL_CHALLENGES);
        EquippedItem newerPractical = inRow(2, SHIELD, T0.plusSeconds(60), 1, EquipmentRow.PRACTICAL);
        equipped(olderAllChallenges, newerPractical);

        reserve(ItemSelectionFilter.none());

        assertThat(reservedIds()).containsExactly(olderAllChallenges.itemInstanceId());
    }

    @Test
    void anEquippedItemWithoutRowIsNeverReserved() {
        EquippedItem withoutRow = inRow(1, COINS, T0, 1, null);
        equipped(withoutRow);

        reserve(ItemSelectionFilter.none());

        assertThat(reservedIds()).isEmpty();
    }

    // ---- is_exam ----------------------------------------------------------------------------

    @Test
    void anItemNotUsableInExamsIsNotReservedWhenTheAttemptIsAnExam() {
        EquippedItem notForExams = notForExams(1, SHIELD, T0, EquipmentRow.PRACTICAL);
        EquippedItem all = item(2, COINS, T0, 1, ApplicableChallengeScope.ALL);
        equipped(notForExams, all);

        reserve(ItemSelectionFilter.none(), true);

        assertThat(reservedIds()).containsExactly(all.itemInstanceId());
    }

    @Test
    void anItemNotUsableInExamsIsReservedWhenTheAttemptIsNotAnExam() {
        EquippedItem notForExams = notForExams(1, SHIELD, T0, EquipmentRow.PRACTICAL);
        equipped(notForExams);

        reserve(ItemSelectionFilter.none(), false);

        assertThat(reservedIds()).containsExactly(notForExams.itemInstanceId());
    }

    @Test
    void anItemNotUsableInExamsStillNeedsTheRowOfTheChallenge() {
        // usable_in_exams only takes an item out of an exam: it never adds a row.
        EquippedItem theoreticalNotForExams = notForExams(1, SHIELD, T0, EquipmentRow.THEORETICAL);
        equipped(theoreticalNotForExams);

        reserve(ItemSelectionFilter.none(), false);
        assertThat(reservedIds()).isEmpty();
        service.reserveApplicableItemsForChallenge(accountId, CHALLENGE, "THEORETICAL", ItemSelectionFilter.none(),
                false);
        assertThat(reservedIds()).containsExactly(theoreticalNotForExams.itemInstanceId());
    }

    @Test
    void itemsUsableInExamsDoNotDependOnIsExam() {
        EquippedItem all = item(1, SHIELD, T0, 1, ApplicableChallengeScope.ALL);
        EquippedItem practical = item(2, XP, T0, 1, ApplicableChallengeScope.PRACTICAL_ONLY);
        EquippedItem theoretical = item(3, COINS, T0, 1, ApplicableChallengeScope.THEORETICAL_ONLY);
        equipped(all, practical, theoretical);

        reserve(ItemSelectionFilter.none(), true);
        List<UUID> asExam = reservedIds();
        reserve(ItemSelectionFilter.none(), false);

        assertThat(asExam).containsExactlyInAnyOrder(all.itemInstanceId(), practical.itemInstanceId());
        assertThat(reservedIds()).isEqualTo(asExam);
    }

    @Test
    void anItemNotUsableInExamsReservedOutsideAnExamKeepsOnePerEffectAndTheCap() {
        EquippedItem oldest = notForExams(1, SHIELD, T0, EquipmentRow.PRACTICAL);
        EquippedItem sameEffect = item(2, SHIELD, T0.plusSeconds(5), 1, ApplicableChallengeScope.ALL);
        EquippedItem otherEffect = notForExams(3, XP, T0.plusSeconds(9), EquipmentRow.PRACTICAL);
        equipped(oldest, sameEffect, otherEffect);

        reserve(new ItemSelectionFilter(true, null, null), false);
        assertThat(reservedIds()).containsExactly(oldest.itemInstanceId(), otherEffect.itemInstanceId());

        reserve(new ItemSelectionFilter(true, null, 1), false);
        assertThat(reservedIds()).containsExactly(oldest.itemInstanceId());
    }

    @Test
    void aRetryWithNothingReservedAppliesTheIsExamOfTheRetry() {
        EquippedItem notForExams = notForExams(1, SHIELD, T0, EquipmentRow.PRACTICAL);
        equipped(notForExams);

        reserve(ItemSelectionFilter.none(), true);
        assertThat(reservedIds()).isEmpty();

        reserve(ItemSelectionFilter.none(), false);
        assertThat(reservedIds()).containsExactly(notForExams.itemInstanceId());
    }

    // ---- items_allowed and max_items --------------------------------------------------------

    @Test
    void itemsNotAllowedReservesNothingWithoutEvenReadingTheEquippedItems() {
        doReturn(List.of()).when(service).findReservedItemsForChallenge(accountId, CHALLENGE);

        List<ReservedItem> result = service.reserveApplicableItemsForChallenge(accountId, CHALLENGE, PRACTICAL,
                new ItemSelectionFilter(false, null, null), false);

        assertThat(result).isEmpty();
        verify(service, never()).findEquippedItems(any());
        verify(service, never()).reserveItemsForChallenge(any(), any(), any());
    }

    @Test
    void aMaximumOfZeroReservesNothingWithoutReadingTheEquippedItems() {
        doReturn(List.of()).when(service).findReservedItemsForChallenge(accountId, CHALLENGE);

        List<ReservedItem> result = service.reserveApplicableItemsForChallenge(accountId, CHALLENGE, PRACTICAL,
                new ItemSelectionFilter(true, null, 0), false);

        assertThat(result).isEmpty();
        verify(service, never()).findEquippedItems(any());
    }

    @Test
    void aMaximumOfOneKeepsASingleInstance() {
        EquippedItem first = item(1, SHIELD, T0, 1, ApplicableChallengeScope.ALL);
        equipped(first, item(2, SHIELD, T0.plusSeconds(5), 1, ApplicableChallengeScope.ALL));

        reserve(new ItemSelectionFilter(true, null, 1));

        assertThat(reservedIds()).containsExactly(first.itemInstanceId());
    }

    @Test
    void aNegativeMaximumBuiltByHandReservesNothingInsteadOfFailing() {
        doReturn(List.of()).when(service).findReservedItemsForChallenge(accountId, CHALLENGE);

        List<ReservedItem> result = service.reserveApplicableItemsForChallenge(accountId, CHALLENGE, PRACTICAL,
                new ItemSelectionFilter(true, null, -1), false);

        assertThat(result).isEmpty();
        verify(service, never()).findEquippedItems(any());
    }

    @Test
    void aMaximumBiggerThanWhatIsEligibleKeepsEverything() {
        equipped(item(1, SHIELD, T0, 1, ApplicableChallengeScope.ALL), item(2, COINS, T0, 1, ApplicableChallengeScope.ALL));

        reserve(new ItemSelectionFilter(true, null, 5));

        assertThat(reservedIds()).hasSize(2);
    }

    // ---- allowed effects --------------------------------------------------------------------

    @Test
    void onlyTheAllowedEffectIsReserved() {
        EquippedItem shield = item(1, SHIELD, T0, 1, ApplicableChallengeScope.ALL);
        equipped(shield, item(2, COINS, T0, 1, ApplicableChallengeScope.ALL));

        reserve(new ItemSelectionFilter(true, List.of(SHIELD), null));

        assertThat(reservedIds()).containsExactly(shield.itemInstanceId());
    }

    @Test
    void anEmptyListOfEffectsAllowsAllOfThem() {
        equipped(item(1, SHIELD, T0, 1, ApplicableChallengeScope.ALL), item(2, COINS, T0, 1, ApplicableChallengeScope.ALL));

        reserve(new ItemSelectionFilter(true, List.of(), null));

        assertThat(reservedIds()).hasSize(2);
    }

    @Test
    void anEffectIsComparedExactlyNotIgnoringCase() {
        equipped(item(1, SHIELD, T0, 1, ApplicableChallengeScope.ALL));

        reserve(new ItemSelectionFilter(true, List.of("absorb_failure"), null));

        assertThat(reservedIds()).isEmpty();
    }

    @Test
    void anUnknownEffectJustMatchesNothing() {
        equipped(item(1, SHIELD, T0, 1, ApplicableChallengeScope.ALL));

        reserve(new ItemSelectionFilter(true, List.of("PROTECT_LIFE"), null));

        assertThat(reservedIds()).isEmpty();
    }

    @Test
    void theEffectIsFilteredBeforeTheCapSoANonAllowedItemNeverTakesTheSlot() {
        EquippedItem oldBoost = item(1, COINS, T0, 1, ApplicableChallengeScope.ALL);
        EquippedItem newerShield = item(2, SHIELD, T0.plusSeconds(60), 1, ApplicableChallengeScope.ALL);
        equipped(oldBoost, newerShield);

        reserve(new ItemSelectionFilter(true, List.of(SHIELD), 1));

        assertThat(reservedIds()).containsExactly(newerShield.itemInstanceId());
    }

    @Test
    void scopeEffectAndCapApplyTogetherInThatOrder() {
        EquippedItem wrongScope = item(1, SHIELD, T0, 1, ApplicableChallengeScope.THEORETICAL_ONLY);
        EquippedItem wrongEffect = item(2, COINS, T0.plusSeconds(1), 1, ApplicableChallengeScope.ALL);
        EquippedItem oldest = item(3, SHIELD, T0.plusSeconds(2), 1, ApplicableChallengeScope.PRACTICAL_ONLY);
        EquippedItem newer = item(4, SHIELD, T0.plusSeconds(3), 1, ApplicableChallengeScope.ALL);
        equipped(wrongScope, wrongEffect, newer, oldest);

        reserve(new ItemSelectionFilter(true, List.of(SHIELD), 1));

        assertThat(reservedIds()).containsExactly(oldest.itemInstanceId());
    }

    @Test
    void anItemWithoutEffectNeverMatchesANonEmptyListOfEffects() {
        equipped(item(1, null, T0, 1, ApplicableChallengeScope.ALL));

        reserve(new ItemSelectionFilter(true, List.of(SHIELD), null));

        assertThat(reservedIds()).isEmpty();
    }

    @Test
    void anItemWithoutEffectStillPassesWhenEveryEffectIsAllowed() {
        EquippedItem noEffect = item(1, null, T0, 1, ApplicableChallengeScope.ALL);
        equipped(noEffect);

        reserve(new ItemSelectionFilter(true, List.of(), null));

        assertThat(reservedIds()).containsExactly(noEffect.itemInstanceId());
    }

    @Test
    void anItemWithoutCreationInstantComesAfterTheOnesThatHaveIt() {
        EquippedItem dated = item(2, SHIELD, T0, 1, ApplicableChallengeScope.ALL);
        equipped(item(1, SHIELD, null, 1, ApplicableChallengeScope.ALL), dated);

        reserve(new ItemSelectionFilter(true, null, 1));

        assertThat(reservedIds()).containsExactly(dated.itemInstanceId());
    }

    // ---- which instance wins when there are more than the cap -------------------------------

    @Test
    void theOldestInstanceWinsFirst() {
        EquippedItem oldest = item(9, SHIELD, T0, 2, ApplicableChallengeScope.ALL);
        equipped(item(1, SHIELD, T0.plusSeconds(10), 1, ApplicableChallengeScope.ALL), oldest, item(2, SHIELD, T0.plusSeconds(5), 1, ApplicableChallengeScope.ALL));

        reserve(new ItemSelectionFilter(true, null, 1));

        assertThat(reservedIds()).containsExactly(oldest.itemInstanceId());
    }

    @Test
    void onTheSameCreationInstantTheOneWithFewerChargesLeftWins() {
        EquippedItem fewer = item(9, SHIELD, T0, 1, ApplicableChallengeScope.ALL);
        equipped(item(1, SHIELD, T0, 2, ApplicableChallengeScope.ALL), fewer, item(2, SHIELD, T0, 3, ApplicableChallengeScope.ALL));

        reserve(new ItemSelectionFilter(true, null, 1));

        assertThat(reservedIds()).containsExactly(fewer.itemInstanceId());
    }

    @Test
    void onAFullTieTheSmallestIdWins() {
        EquippedItem smallest = item(1, SHIELD, T0, 1, ApplicableChallengeScope.ALL);
        equipped(item(3, SHIELD, T0, 1, ApplicableChallengeScope.ALL), smallest, item(2, SHIELD, T0, 1, ApplicableChallengeScope.ALL));

        reserve(new ItemSelectionFilter(true, null, 1));

        assertThat(reservedIds()).containsExactly(smallest.itemInstanceId());
    }

    @Test
    void theChoiceDoesNotDependOnTheOrderTheRepositoryReturnsThem() {
        EquippedItem first = item(1, SHIELD, T0, 1, ApplicableChallengeScope.ALL);
        EquippedItem second = item(2, SHIELD, T0.plusSeconds(1), 1, ApplicableChallengeScope.ALL);
        equipped(second, first);

        reserve(new ItemSelectionFilter(true, null, 1));
        List<UUID> forward = reservedIds();
        equipped(first, second);
        reserve(new ItemSelectionFilter(true, null, 1));

        assertThat(forward).containsExactly(first.itemInstanceId());
        assertThat(reservedIds()).containsExactly(first.itemInstanceId());
    }

    @Test
    void onAFullTieAnIdStartingWithEightWinsOverOneStartingWithSevenBecauseUuidOrderIsSigned() {
        // UUID.compareTo compares both halves as signed longs: the high half of
        // 8000... is negative, so it sorts before 7000..., unlike the text order.
        EquippedItem startsWithSeven = itemWithId(UUID.fromString("70000000-0000-0000-0000-000000000000"),
                XP, T0, 1);
        EquippedItem startsWithEight = itemWithId(UUID.fromString("80000000-0000-0000-0000-000000000000"),
                XP, T0, 1);

        equipped(startsWithSeven, startsWithEight);
        reserve(ItemSelectionFilter.none());
        List<UUID> sevenFirst = reservedIds();
        equipped(startsWithEight, startsWithSeven);
        reserve(ItemSelectionFilter.none());

        assertThat(sevenFirst).containsExactly(startsWithEight.itemInstanceId());
        assertThat(reservedIds()).containsExactly(startsWithEight.itemInstanceId());
    }

    // ---- one item per effect (team decision 2026-10-18) -------------------------------------

    @Test
    void twoItemsOfTheSameEffectReserveOnlyOne() {
        EquippedItem first = item(1, XP, T0, 1, ApplicableChallengeScope.ALL);
        equipped(first, item(2, XP, T0.plusSeconds(5), 1, ApplicableChallengeScope.ALL));

        reserve(ItemSelectionFilter.none());

        assertThat(reservedIds()).containsExactly(first.itemInstanceId());
    }

    @Test
    void ofTwoItemsWithTheSameEffectTheOldestWins() {
        EquippedItem oldest = item(9, COINS, T0, 3, ApplicableChallengeScope.ALL);
        equipped(item(1, COINS, T0.plusSeconds(10), 1, ApplicableChallengeScope.ALL), oldest);

        reserve(ItemSelectionFilter.none());

        assertThat(reservedIds()).containsExactly(oldest.itemInstanceId());
    }

    @Test
    void onTheSameCreationInstantTheDuplicateWithFewerChargesWins() {
        EquippedItem fewer = item(9, COINS, T0, 1, ApplicableChallengeScope.ALL);
        equipped(item(1, COINS, T0, 2, ApplicableChallengeScope.ALL), fewer);

        reserve(ItemSelectionFilter.none());

        assertThat(reservedIds()).containsExactly(fewer.itemInstanceId());
    }

    @Test
    void onAFullTieTheDuplicateWithTheSmallestIdWins() {
        EquippedItem smallest = item(1, SHIELD, T0, 1, ApplicableChallengeScope.ALL);
        equipped(item(3, SHIELD, T0, 1, ApplicableChallengeScope.ALL), smallest);

        reserve(ItemSelectionFilter.none());

        assertThat(reservedIds()).containsExactly(smallest.itemInstanceId());
    }

    @Test
    void itemsOfDifferentEffectsAreAllReservedWithoutACap() {
        EquippedItem shield = item(1, SHIELD, T0, 1, ApplicableChallengeScope.ALL);
        EquippedItem xp = item(2, XP, T0, 1, ApplicableChallengeScope.ALL);
        EquippedItem coins = item(3, COINS, T0, 1, ApplicableChallengeScope.ALL);
        equipped(shield, xp, coins);

        reserve(ItemSelectionFilter.none());

        assertThat(reservedIds()).containsExactlyInAnyOrder(shield.itemInstanceId(), xp.itemInstanceId(),
                coins.itemInstanceId());
    }

    @Test
    void theCapCountsEffectsSoADuplicateDoesNotTakeTheSlotOfAnotherEffect() {
        EquippedItem shield = item(1, SHIELD, T0, 1, ApplicableChallengeScope.ALL);
        EquippedItem duplicateShield = item(2, SHIELD, T0.plusSeconds(1), 1, ApplicableChallengeScope.ALL);
        EquippedItem xp = item(3, XP, T0.plusSeconds(2), 1, ApplicableChallengeScope.ALL);
        equipped(shield, duplicateShield, xp);

        reserve(new ItemSelectionFilter(true, null, 2));

        assertThat(reservedIds()).containsExactly(shield.itemInstanceId(), xp.itemInstanceId());
    }

    @Test
    void aMaximumOfOneWithTwoEffectsAndADuplicateKeepsTheFirstOnly() {
        EquippedItem shield = item(1, SHIELD, T0, 1, ApplicableChallengeScope.ALL);
        equipped(shield, item(2, SHIELD, T0.plusSeconds(1), 1, ApplicableChallengeScope.ALL), item(3, XP, T0.plusSeconds(2), 1, ApplicableChallengeScope.ALL));

        reserve(new ItemSelectionFilter(true, null, 1));

        assertThat(reservedIds()).containsExactly(shield.itemInstanceId());
    }

    @Test
    void withAllowedEffectsAndADuplicateOnlyOneOfTheAllowedEffectIsReserved() {
        EquippedItem oldestXp = item(1, XP, T0, 1, ApplicableChallengeScope.ALL);
        equipped(item(2, XP, T0.plusSeconds(1), 1, ApplicableChallengeScope.ALL), oldestXp, item(3, SHIELD, T0, 1, ApplicableChallengeScope.ALL));

        reserve(new ItemSelectionFilter(true, List.of(XP), null));

        assertThat(reservedIds()).containsExactly(oldestXp.itemInstanceId());
    }

    @Test
    void theEffectIsComparedAsExactTextSoDifferentCodesAreDifferentEffects() {
        EquippedItem boostXp = item(1, XP, T0, 1, ApplicableChallengeScope.ALL);
        EquippedItem coinsBoost = item(2, COINS, T0, 1, ApplicableChallengeScope.ALL);
        equipped(boostXp, coinsBoost);

        reserve(ItemSelectionFilter.none());

        assertThat(reservedIds()).containsExactlyInAnyOrder(boostXp.itemInstanceId(), coinsBoost.itemInstanceId());
    }

    @Test
    void itemsWithoutEffectAreNotGroupedTogether() {
        EquippedItem first = item(1, null, T0, 1, ApplicableChallengeScope.ALL);
        EquippedItem second = item(2, null, T0, 1, ApplicableChallengeScope.ALL);
        equipped(first, second);

        reserve(ItemSelectionFilter.none());

        assertThat(reservedIds()).containsExactly(first.itemInstanceId(), second.itemInstanceId());
    }

    @Test
    void aDuplicateShieldAndAnotherItemReserveOneShieldAndTheOtherItem() {
        EquippedItem shield = item(1, SHIELD, T0, 1, ApplicableChallengeScope.ALL);
        EquippedItem xp = item(3, XP, T0, 1, ApplicableChallengeScope.ALL);
        equipped(item(2, SHIELD, T0.plusSeconds(1), 1, ApplicableChallengeScope.ALL), xp, shield);

        reserve(ItemSelectionFilter.none());

        assertThat(reservedIds()).containsExactlyInAnyOrder(shield.itemInstanceId(), xp.itemInstanceId());
    }

    @Test
    void aDuplicateThatDoesNotApplyByScopeNeverDisplacesTheOneThatDoes() {
        EquippedItem applicable = item(2, XP, T0.plusSeconds(10), 1, ApplicableChallengeScope.ALL);
        equipped(item(1, XP, T0, 1, ApplicableChallengeScope.THEORETICAL_ONLY), applicable);

        reserve(ItemSelectionFilter.none());

        assertThat(reservedIds()).containsExactly(applicable.itemInstanceId());
    }

    @Test
    void ofTwoItemsWithTheSameEffectOneWithoutCreationInstantLoses() {
        EquippedItem dated = item(2, XP, T0, 1, ApplicableChallengeScope.ALL);
        equipped(item(1, XP, null, 1, ApplicableChallengeScope.ALL), dated);

        reserve(ItemSelectionFilter.none());

        assertThat(reservedIds()).containsExactly(dated.itemInstanceId());
    }

    @Test
    void ofTwoItemsWithTheSameEffectTheOneWithFewerChargesLeftWinsOverOneWithMany() {
        EquippedItem oneCharge = item(9, COINS, T0, 1, ApplicableChallengeScope.ALL);
        equipped(item(1, COINS, T0, 3, ApplicableChallengeScope.ALL), oneCharge);

        reserve(ItemSelectionFilter.none());

        assertThat(reservedIds()).containsExactly(oneCharge.itemInstanceId());
    }

    // ---- boosts without a factor (tpi-accounting#439) ----------------------------------------

    @Test
    void aBoostWithoutAFactorIsLeftOutAndTheRestIsReserved() {
        EquippedItem old = boostWithoutFactor(1, COINS, T0);
        EquippedItem shield = item(2, SHIELD, T0, 1, ApplicableChallengeScope.ALL);
        equipped(old, shield);

        reserve(ItemSelectionFilter.none());

        assertThat(reservedIds()).containsExactly(shield.itemInstanceId());
    }

    @Test
    void aNewBoostWinsOverAnOlderOneWithoutAFactorOfTheSameEffect() {
        EquippedItem old = boostWithoutFactor(1, COINS, T0);
        EquippedItem bought = item(2, COINS, T0.plusSeconds(60), 1, ApplicableChallengeScope.ALL);
        equipped(old, bought);

        reserve(ItemSelectionFilter.none());

        assertThat(reservedIds()).containsExactly(bought.itemInstanceId());
    }

    @Test
    void aBoostWithoutAFactorDoesNotTakeAPlaceOfTheTeachersCap() {
        EquippedItem old = boostWithoutFactor(1, XP, T0);
        EquippedItem bought = item(2, COINS, T0.plusSeconds(60), 1, ApplicableChallengeScope.ALL);
        equipped(old, bought);

        reserve(new ItemSelectionFilter(true, null, 1));

        assertThat(reservedIds()).containsExactly(bought.itemInstanceId());
    }

    @Test
    void aShieldNeedsNoFactor() {
        EquippedItem shield = item(1, SHIELD, T0, 1, ApplicableChallengeScope.ALL);
        equipped(shield);

        reserve(ItemSelectionFilter.none());

        assertThat(shield.multiplier()).isNull();
        assertThat(reservedIds()).containsExactly(shield.itemInstanceId());
    }

    // ---- retry ------------------------------------------------------------------------------

    @Test
    void aRetryReturnsTheItemsAlreadyReservedWhateverTheNewFilterSays() {
        List<ReservedItem> already = List.of(new ReservedItem(UUID.randomUUID(), SHIELD, null));
        doReturn(already).when(service).findReservedItemsForChallenge(accountId, CHALLENGE);

        List<ReservedItem> result = service.reserveApplicableItemsForChallenge(accountId, CHALLENGE, PRACTICAL,
                new ItemSelectionFilter(false, List.of(COINS), 0), false);

        assertThat(result).isSameAs(already);
        verify(service, never()).findEquippedItems(any());
        verify(service, never()).reserveItemsForChallenge(any(), any(), any());
    }

    // ---- helpers ----------------------------------------------------------------------------

    private void equipped(EquippedItem... items) {
        doReturn(List.of()).when(service).findReservedItemsForChallenge(accountId, CHALLENGE);
        doReturn(List.of(items)).when(service).findEquippedItems(accountId);
        doReturn(List.of()).when(service).reserveItemsForChallenge(any(), any(), any());
    }

    private void reserve(ItemSelectionFilter filter) {
        reserve(filter, false);
    }

    private void reserve(ItemSelectionFilter filter, boolean isExam) {
        service.reserveApplicableItemsForChallenge(accountId, CHALLENGE, PRACTICAL, filter, isExam);
    }

    @SuppressWarnings("unchecked")
    private List<UUID> reservedIds() {
        ArgumentCaptor<List<UUID>> captor = ArgumentCaptor.forClass(List.class);
        verify(service, atLeastOnce()).reserveItemsForChallenge(any(), any(), captor.capture());
        return captor.getValue();
    }

    // The row a student would pick for the scope in a practical challenge: the
    // tests of the filter reserve for PRACTICAL, so an ALL item goes to Practical.
    private static EquippedItem item(int idNumber, String effect, Instant created, int remainingUses,
                                     ApplicableChallengeScope scope) {
        EquipmentRow defaultRow = EquipmentRow.defaultRowFor(scope);
        EquipmentRow row = defaultRow == EquipmentRow.ALL_CHALLENGES ? EquipmentRow.PRACTICAL : defaultRow;
        return inRow(idNumber, effect, created, remainingUses, row);
    }

    private static EquippedItem inRow(int idNumber, String effect, Instant created, int remainingUses,
                                      EquipmentRow row) {
        return equippedItem(idNumber, effect, created, remainingUses, row, InventoryItemFixtures.factorFor(effect));
    }

    /** An item the professor kept out of exams: usable_in_exams = false (tpi-market#352). */
    private static EquippedItem notForExams(int idNumber, String effect, Instant created, EquipmentRow row) {
        return new EquippedItem(new UUID(0L, idNumber), row, effect, created, 1,
                InventoryItemFixtures.factorFor(effect), false);
    }

    /** A boost credited before tpi-accounting#439: it has no factor, on purpose. */
    private static EquippedItem boostWithoutFactor(int idNumber, String effect, Instant created) {
        return equippedItem(idNumber, effect, created, 1, EquipmentRow.PRACTICAL, null);
    }

    private static EquippedItem equippedItem(int idNumber, String effect, Instant created, int remainingUses,
                                             EquipmentRow row, BigDecimal multiplier) {
        return new EquippedItem(new UUID(0L, idNumber), row, effect, created, remainingUses, multiplier, true);
    }

    private static EquippedItem itemWithId(UUID id, String effect, Instant created, int remainingUses) {
        return new EquippedItem(id, EquipmentRow.ALL_CHALLENGES, effect, created, remainingUses,
                InventoryItemFixtures.factorFor(effect), true);
    }
}
