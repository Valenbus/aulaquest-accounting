package ar.edu.utn.frc.tup.p4.dtos.lifeholds;

/**
 * eventType values that Accounting publishes about a life hold on
 * accounting.events, so Motor learns that an attempt in
 * progress lost its reserved life.
 */
public enum LifeHoldEventType {
    /** Released by an account deactivation or by CHALLENGE_ABORTED from Motor. */
    LIFE_HOLD_RELEASED
}
