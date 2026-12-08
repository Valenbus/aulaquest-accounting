package ar.edu.utn.frc.tup.p4.exceptions.lives;

/**
 * Se lanza cuando un asiento de vidas no respeta las reglas de su tipo de
 * movimiento (signo, cantidad, referencia o auditoria). El asiento no se crea:
 * un dato incompatible nunca se ajusta en silencio para poder guardarlo.
 */
public class InvalidLivesLedgerEntryException extends RuntimeException {

    /** Version de serializacion. */
    private static final long serialVersionUID = 1L;

    /**
     * Construye la excepcion con el motivo del rechazo.
     * @param message regla que el asiento no cumple
     */
    public InvalidLivesLedgerEntryException(String message) {
        super(message);
    }

    /**
     * Construye la excepcion con el motivo del rechazo y su causa.
     * @param message regla que el asiento no cumple
     * @param cause error original que revelo el problema
     */
    public InvalidLivesLedgerEntryException(String message, Throwable cause) {
        super(message, cause);
    }
}
