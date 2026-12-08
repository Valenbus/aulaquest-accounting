package ar.edu.utn.frc.tup.p4.services.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReservationResponse;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemSelectionFilter;

/**
 * Reserves the applicable EQUIPPED items of a student and, when the attempt puts
 * a life at stake, one life, before a challenge attempt starts, for the Challenge
 * Engine ({@code POST .../challenge-reservations}).
 * <p>Idempotent per {@code accountId + challengeId} (a single hold forever,
 * team decision 2026-09-22): if a {@code PENDING} hold already exists for that
 * pair, no new one is created: the existing one is returned, and the items are
 * not reserved again. Without a life at stake there is no hold: a retry is
 * recognized by the items already {@code RESERVED} for that {@code challengeId}.
 * <p>An attempt that already has a closure in the registry of closures
 * ({@code challenge_settlements}) is rejected, with or without a hold. Known
 * limit: attempts closed before that table existed have no row (no backfill).
 * <p>A retry never applies its item filter again. Known limit (risk R5 of the
 * item filter): if the first request reserved no item and created no hold, a
 * retry of the still open attempt is not recognized.
 * <p>{@code contentType} decides which {@code EQUIPPED} items apply, by the
 * row where each was equipped: the practical row for practical challenges,
 * the theoretical row for theoretical ones and the all-challenges row for
 * both. When {@code isExam} is
 * {@code true}, only the items usable in exams apply (tpi-market#352). At most
 * one item per effect is reserved; the others stay {@code EQUIPPED}.
 * <p>{@code isExam} is not stored: a retry with no hold and nothing reserved
 * applies its own (same limit as the item filter; see the model, 4.b.b.b).
 */
@SuppressWarnings("PMD.CommentSize")
public interface ChallengeReservationService {

    /**
     * Reserves the applicable equipped items for an attempt and, if a life is at
     * stake, the life too.
     * @param studentId student that owns the account (external id from Cursos)
     * @param courseId course the account belongs to (external id from Cursos)
     * @param challengeId challenge being reserved for (external id from Motor)
     * @param contentType exactly THEORETICAL or PRACTICAL (the controller rejects
     *                    anything else); decides which items apply
     * @param lifeAtStake whether the attempt risks a life; with {@code false} no hold
     *                    is created
     * @param itemFilter the teacher's item policy; {@code none()} if there is none
     * @param isExam whether the attempt is an exam; {@code false} if absent
     * @return the reservation created, or the existing one on a retry
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException
     *         when the account does not exist
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException
     *         when the account exists but is inactive
     * @throws ar.edu.utn.frc.tup.p4.exceptions.lifeholds.InsufficientLivesException
     *         when a life is at stake and none is available to reserve
     * @throws ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldInvalidStateException
     *         when a hold already exists for that {@code challengeId} but is not
     *         {@code PENDING}: that {@code challengeId} is already resolved, and
     *         Motor must retry with a new one, not this one
     * @throws ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadySettledException
     *         when the attempt already has a settlement in the registry of closures
     * @throws ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadyAbortedException
     *         when the attempt was already aborted in the registry of closures
     * @throws ar.edu.utn.frc.tup.p4.exceptions.inventory.ItemNotAvailableException
     *         when an equipped item stopped being available before it was reserved;
     *         the whole transaction rolls back, the hold included
     */
    ChallengeReservationResponse createChallengeReservation(String studentId, String courseId, String challengeId,
            String contentType, boolean lifeAtStake, ItemSelectionFilter itemFilter, boolean isExam);

}
