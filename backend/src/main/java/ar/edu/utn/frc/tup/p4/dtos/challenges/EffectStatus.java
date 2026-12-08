package ar.edu.utn.frc.tup.p4.dtos.challenges;

/** Knowledge Accounting has of one block of the economic outcome. */
public enum EffectStatus {

    /** The block is known and its values are exact, a zero included. */
    CONFIRMED,

    /** The attempt is not settled yet: nothing to report. */
    PENDING,

    /** Settled without enough evidence to state the block. */
    UNKNOWN
}
