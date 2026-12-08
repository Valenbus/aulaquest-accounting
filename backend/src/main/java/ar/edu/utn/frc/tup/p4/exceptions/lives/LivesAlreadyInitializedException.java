package ar.edu.utn.frc.tup.p4.exceptions.lives;

import java.util.UUID;

/**
 * Se pidio inicializar las vidas de una cuenta que no es nueva: ya tiene vidas,
 * perdidas o reservas, o ya tiene su asiento INITIAL_CREDIT.
 */
public final class LivesAlreadyInitializedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Crea el error con la cuenta afectada.
     * @param accountId cuenta que ya fue inicializada
     */
    public LivesAlreadyInitializedException(UUID accountId) {
        super("Lives were already initialized for account " + accountId);
    }
}
