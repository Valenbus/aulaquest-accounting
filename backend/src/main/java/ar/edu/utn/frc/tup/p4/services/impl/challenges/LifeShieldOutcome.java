package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptState;

/**
 * What the rectification of an attempt did to its life and its shield.
 * @param state life and shield state the attempt is left in, for the next
 *     revision
 * @param lifeDelta effective change of currentLives; zero if nothing moved
 * @param chargesDelta -1 if a charge of the shield was spent, +1 if it came
 *     back, 0 otherwise
 */
record LifeShieldOutcome(AttemptState state, int lifeDelta, int chargesDelta) {

    /**
     * The attempt keeps its state: nothing moved.
     * @param state state of the attempt, which does not change
     * @return an outcome with no movement
     */
    static LifeShieldOutcome unchanged(AttemptState state) {
        return new LifeShieldOutcome(state, 0, 0);
    }
}
