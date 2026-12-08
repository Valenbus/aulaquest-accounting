package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

/**
 * How the resource and the movement type filters of the movements of a cohort combine. ALL, the
 * behavior without the parameter: a movement must be of a resource asked for and of a type asked
 * for. ANY, with {@code match=any}: a movement of a resource asked for matches whatever its type,
 * and a movement of a type asked for matches whatever its resource, so the front can ask for
 * several filters of different kinds at once and still get one page from the server.
 */
public enum MovementMatch {
    /** Resource and type together: the behavior without the parameter. */
    ALL,
    /** Resource or type: a movement passes either filter. */
    ANY
}
