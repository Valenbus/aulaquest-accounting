package ar.edu.utn.frc.tup.p4.support;

import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReservationResponse;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeReservationService;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemSelectionFilter;

/**
 * Reusable fixture of the challenge reservation: reserves the applicable EQUIPPED items and,
 * when a life is at stake, one life, for an attempt. For integration tests that need a challenge
 * already started before exercising the closure (settlement, cancellation, expiry).
 * <p>Goes through the real {@link ChallengeReservationService#createChallengeReservation},
 * the same orchestrator behind Motor's {@code POST .../challenge-reservations}, never a raw
 * {@code INSERT} into {@code life_holds}. Requires {@code app.lifeholds.enabled=true},
 * {@code app.lives.writer.enabled=true}, {@code app.inventory.writer.enabled=true} and
 * {@code app.challenges.reservations.enabled=true} on the test. Unlike
 * {@link LifeHoldFixtures}, this service opens its own {@code READ_COMMITTED} transaction:
 * call it <b>outside</b> any {@code TransactionTemplate}, not inside one.
 * <p>The items are not created here: the account comes from {@link StudentAccountFixtures}
 * and any EQUIPPED item from the inventory flow, so with none the response has an empty
 * {@code reservedItems}. {@code challengeId} is Motor's attempt id (decision 2026-09-28).
 */
public final class ChallengeReservationFixtures {

    /** Content type that lets items of scope {@code ALL} and {@code PRACTICAL_ONLY} apply. */
    public static final String PRACTICAL = "PRACTICAL";

    private ChallengeReservationFixtures() {
    }

    /**
     * Reserves a life and the applicable items for {@code challengeId}, as a practical
     * challenge with a life at stake.
     * @param service real {@link ChallengeReservationService} bean, injected by the test
     * @param account account created by {@link StudentAccountFixtures}, with at least one life
     * @param challengeId Motor's attempt id
     * @return the reservation created
     */
    public static ChallengeReservationResponse reserve(ChallengeReservationService service,
                                                       StudentAccountFixtures.CreatedAccount account,
                                                       String challengeId) {
        return reserve(service, account, challengeId, PRACTICAL, true);
    }

    /**
     * Same as {@link #reserve(ChallengeReservationService, StudentAccountFixtures.CreatedAccount, String)},
     * with a chosen content type and whether a life is at stake.
     * @param service real {@link ChallengeReservationService} bean, injected by the test
     * @param account account created by {@link StudentAccountFixtures}, with at least one life
     * @param challengeId Motor's attempt id
     * @param contentType {@code THEORETICAL} or {@code PRACTICAL}; decides which items apply
     * @param lifeAtStake whether the attempt puts a life at stake; {@code false} reserves only the items
     * @return the reservation created
     */
    public static ChallengeReservationResponse reserve(ChallengeReservationService service,
                                                       StudentAccountFixtures.CreatedAccount account,
                                                       String challengeId, String contentType, boolean lifeAtStake) {
        return reserve(service, account, challengeId, contentType, lifeAtStake, ItemSelectionFilter.none());
    }

    /**
     * Same as the overload without a filter, with the teacher's item policy.
     * @param service real {@link ChallengeReservationService} bean, injected by the test
     * @param account account created by {@link StudentAccountFixtures}, with at least one life
     * @param challengeId Motor's attempt id
     * @param contentType {@code THEORETICAL} or {@code PRACTICAL}; decides which items apply
     * @param lifeAtStake whether the attempt puts a life at stake
     * @param itemFilter item policy of the challenge version
     * @return the reservation created
     */
    public static ChallengeReservationResponse reserve(ChallengeReservationService service,
                                                       StudentAccountFixtures.CreatedAccount account,
                                                       String challengeId, String contentType, boolean lifeAtStake,
                                                       ItemSelectionFilter itemFilter) {
        return service.createChallengeReservation(account.key().studentId(), account.key().courseCohortId(),
                challengeId, contentType, lifeAtStake, itemFilter, false);
    }
}
