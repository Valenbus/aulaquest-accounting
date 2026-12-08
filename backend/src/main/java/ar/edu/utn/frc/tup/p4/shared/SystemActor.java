package ar.edu.utn.frc.tup.p4.shared;

/**
 * Actor que se registra en las columnas de auditoria cuando no hay persona
 * detras de una escritura: consumers, relay y jobs programados.
 * PROVISORIO: el valor exacto sigue abierto en las reglas del proyecto. Esta
 * centralizado aca para que sea un cambio de una linea cuando se defina.
 */
public final class SystemActor {

    /** Identificador que se guarda cuando no hay persona detras. */
    public static final String SYSTEM_USER_ID = "00000000-0000-0000-0000-000000000000";

    /** Clase de utilidad, nunca se instancia. */
    private SystemActor() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Devuelve el identificador usado cuando no hay persona detras.
     * @return el identificador del actor de sistema
     */
    public static String systemUserId() {
        return SYSTEM_USER_ID;
    }
}
