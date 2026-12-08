package ar.edu.utn.frc.tup.p4.services.messaging;

import ar.edu.utn.frc.tup.p4.exceptions.messaging.CommandRejectedException;

/**
 * Lo que aporta cada dominio a CommandReplyProcessor: que ejecuta y como
 * contesta. El procesador escribe la respuesta en el outbox y la guarda.
 */
@FunctionalInterface
public interface ReplyingCommand {

    /**
     * Hace el cambio de negocio dentro de la transaccion del intento y arma su
     * respuesta. Un rechazo de negocio se lanza como CommandRejectedException,
     * con lo que el intento se revierte entero.
     * @return la respuesta a publicar
     */
    OutboxMessage apply();

    /**
     * Arma la respuesta de rechazo, dentro de su propia transaccion, solo si
     * ninguna otra entrega contesto el comando antes. Un comando sin rechazos
     * de negocio deja la implementacion por defecto.
     * @param rejection el rechazo que lanzo {@link #apply}
     * @return la respuesta de rechazo a publicar
     */
    default OutboxMessage rejectionReply(CommandRejectedException rejection) {
        throw new IllegalStateException("El comando no declara rechazos de negocio", rejection);
    }
}
