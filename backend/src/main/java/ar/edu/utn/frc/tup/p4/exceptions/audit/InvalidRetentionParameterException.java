package ar.edu.utn.frc.tup.p4.exceptions.audit;

/**
 * Backoffice contesto el GET de PAR-16, pero el cuerpo no sirve: no es
 * JSON, es otra clave o el valor no es un entero valido. Sin un plazo valido no
 * se borra nada: no hay valor por defecto.
 */
public final class InvalidRetentionParameterException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /**
     * Arma el rechazo.
     * @param message que esta mal en la respuesta, sin su contenido
     * @param cause la falla de lectura o de validacion, o null
     */
    public InvalidRetentionParameterException(String message, Throwable cause) {
        super(message, cause);
    }
}
