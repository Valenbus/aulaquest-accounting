package ar.edu.utn.frc.tup.p4.exceptions.lives;

/**
 * El mensaje de compra de vidas no es valido: cantidad no entera o no positiva,
 * o falta el orderId o la identidad de la cuenta. No se toca ningun saldo.
 */
public class InvalidLivePurchaseException extends RuntimeException {

    /** Version de serializacion. */
    private static final long serialVersionUID = 1L;

    /**
     * Construye la excepcion con el motivo del rechazo.
     * @param message dato de la compra que no es valido
     */
    public InvalidLivePurchaseException(String message) {
        super(message);
    }

    /**
     * Construye la excepcion con el motivo del rechazo y su causa.
     * @param message dato de la compra que no es valido
     * @param cause error original que revelo el problema
     */
    public InvalidLivePurchaseException(String message, Throwable cause) {
        super(message, cause);
    }
}
