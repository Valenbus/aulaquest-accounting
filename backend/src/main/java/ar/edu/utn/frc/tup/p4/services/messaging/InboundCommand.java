package ar.edu.utn.frc.tup.p4.services.messaging;

import java.util.Objects;

/**
 * Datos del sobre con los que se registra un comando en processed_events.
 * @param eventId eventId del sobre; con el se deduplica
 * @param eventType eventType del sobre
 * @param producer producer del sobre
 */
public record InboundCommand(String eventId, String eventType, String producer) {

    /** Rechaza un dato faltante: sin ellos el comando no se puede registrar. */
    public InboundCommand {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(producer, "producer");
    }
}
