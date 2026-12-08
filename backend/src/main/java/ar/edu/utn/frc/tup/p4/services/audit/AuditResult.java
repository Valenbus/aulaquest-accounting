package ar.edu.utn.frc.tup.p4.services.audit;

/**
 * Resultado de una accion auditada. Es un campo fijo de la linea de
 * accounting.audit: se audita lo que paso, no lo que se intento.
 */
public enum AuditResult {

    /** La accion se aplico. */
    SUCCESS,

    /** La accion se rechazo por una regla de negocio o de permisos. */
    REJECTED,

    /** El pedido ya se habia procesado y no se volvio a aplicar. */
    DUPLICATE,

    /** Se detecto un invariante roto: alguien tiene que intervenir. Sale como ERROR. */
    CRITICAL
}
