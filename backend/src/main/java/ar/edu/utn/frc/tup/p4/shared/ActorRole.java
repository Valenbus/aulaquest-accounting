package ar.edu.utn.frc.tup.p4.shared;

/**
 * Roles of performed_by_actor_role. Each flow decides who may use one:
 * the direct reversal only an ADMIN, a settled attempt also a PROFESSOR
 * (through Motor), and the purchase refund of Market a SERVICE (#435).
 */
public enum ActorRole {
    /** Administrator: may ask for any reversal. */
    ADMIN,
    /** Professor who asked, through Motor, to reverse a settled attempt. */
    PROFESSOR,
    /** Market, with nobody behind it, refunding a purchase it could not deliver (#435). */
    SERVICE
}
