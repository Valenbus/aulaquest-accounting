import type {
  BackendLifeMovementType,
  BackendLivesMovement,
} from './accounting-http/backend-accounting.dto';

/**
 * Waits before reading again while the result is still being settled: Motor corrects and
 * Accounting settles a closure within seconds, so a few growing retries cover it without a button.
 * The first ones come soon: most closures are settled in a second or two.
 */
export const SETTLE_RETRY_MS: readonly number[] = [500, 1000, 1500, 2000, 3000];

/**
 * Lives entries an attempt leaves, and the ones that correct its loss, all kept with the attempt:
 * the deduction, its reversal and the loss adjustments of a changed grade. The recovery
 * adjustments correct a life given back, not the one lost, so they stay out (as the coins ones).
 * Typed with the lives ledger types, so a renamed type does not compile.
 */
const ATTEMPT_LIFE_ENTRIES: ReadonlySet<BackendLifeMovementType> = new Set<BackendLifeMovementType>(
  [
    'CHALLENGE_DEDUCT',
    'LIFE_REVERSAL',
    'CHALLENGE_LOSS_ADJUSTMENT_DEBIT',
    'CHALLENGE_LOSS_ADJUSTMENT_CREDIT',
  ],
);

/**
 * Whether the attempt cost the student a life, after the professor's corrections: the deduction
 * and what corrects it (a reversal, or the adjustment of a changed grade) keep the attempt as
 * their source, so their sum says it. A shield or a non-final attempt leaves no deduction.
 */
export function lostALife(
  movements: readonly BackendLivesMovement[] | null | undefined,
  attemptId: string,
): boolean {
  const net = (movements ?? [])
    .filter(
      movement =>
        movement.sourceReferenceId === attemptId && ATTEMPT_LIFE_ENTRIES.has(movement.movementType),
    )
    .reduce((sum, movement) => sum + movement.quantity, 0);
  return net < 0;
}
