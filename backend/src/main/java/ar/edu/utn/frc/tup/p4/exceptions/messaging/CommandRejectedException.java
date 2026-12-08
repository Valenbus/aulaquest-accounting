package ar.edu.utn.frc.tup.p4.exceptions.messaging;

/**
 * Un comando termino en un rechazo de negocio: un resultado valido y final,
 * que se contesta con la respuesta de rechazo del dominio y nunca se
 * reintenta. No es una falla tecnica. Cada dominio la extiende con su motivo.
 */
public class CommandRejectedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Crea un rechazo.
     * @param message detalle del rechazo
     * @param cause excepcion de dominio que lo provoco, o null
     */
    public CommandRejectedException(String message, Throwable cause) {
        super(message, cause);
    }
}
