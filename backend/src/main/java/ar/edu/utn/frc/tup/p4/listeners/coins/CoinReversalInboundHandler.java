package ar.edu.utn.frc.tup.p4.listeners.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerReversalRequest;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinReversalEventType;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import ar.edu.utn.frc.tup.p4.services.coins.CoinReversalRequestHandler;
import ar.edu.utn.frc.tup.p4.services.messaging.AccountingTopic;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventHandler;
import ar.edu.utn.frc.tup.p4.shared.Uuids;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

// Aca solo se controla la forma (UUID, numero, texto). Las reglas de negocio
// (asiento inexistente, monto esperado, rol ADMIN) son del handler, que las
// responde como rechazo y no como mensaje mal formado.
/**
 * Conecta el pedido de reversion de monedas de BackOffice, que llega por
 * accounting.events, con CoinReversalRequestHandler.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.coins.reversal-handler.enabled", havingValue = "true")
public class CoinReversalInboundHandler implements InboundEventHandler {

    /** Pedido de reversion de un asiento de monedas. */
    static final String REVERSAL_REQUESTED = CoinReversalEventType.COIN_LEDGER_REVERSAL_REQUESTED.name();

    /** Caso de uso de reversion, con su idempotencia. */
    private final CoinReversalRequestHandler handler;

    /**
     * {@inheritDoc}
     */
    @Override
    public String topic() {
        return AccountingTopic.ACCOUNTING_EVENTS.topicName();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Set<String> eventTypes() {
        return Set.of(REVERSAL_REQUESTED);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void handle(InboundEvent event) {
        JsonNode payload = event.payload();
        handler.handle(new CoinLedgerReversalRequest(event.eventId(), event.producer(),
                uuid(event, payload, "ledger_entry_id"), amount(event, payload), text(payload, "description"),
                uuid(event, payload, "actor_id"), text(payload, "actor_role")));
    }

    private static UUID uuid(InboundEvent event, JsonNode payload, String field) {
        JsonNode value = payload.path(field);
        if (!value.isTextual()) {
            throw malformed(event, field + " is required");
        }
        // UUID.fromString acepta grupos mas cortos y los completa con ceros: un id
        // al que le falta un caracter terminaria como "asiento inexistente".
        if (!Uuids.isUuid(value.asText())) {
            throw malformed(event, field + " is not a UUID");
        }
        try {
            return UUID.fromString(value.asText());
        } catch (IllegalArgumentException e) {
            throw new MalformedInboundEventException(REVERSAL_REQUESTED + " " + event.eventId() + ": " + field
                    + " is not a UUID", e);
        }
    }

    private static BigDecimal amount(InboundEvent event, JsonNode payload) {
        JsonNode value = payload.path("expected_amount");
        if (!value.isNumber()) {
            throw malformed(event, "expected_amount must be a number");
        }
        // El mapper lee los decimales como double: uno fuera de rango queda en
        // Infinity y decimalValue() tira NumberFormatException (igual que en
        // ChallengeCoinsReader). Es un mensaje mal formado, no una falla a reintentar.
        try {
            return value.decimalValue();
        } catch (NumberFormatException e) {
            throw new MalformedInboundEventException(REVERSAL_REQUESTED + " " + event.eventId()
                    + ": expected_amount is out of range", e);
        }
    }

    private static String text(JsonNode payload, String field) {
        JsonNode value = payload.path(field);
        return value.isTextual() ? value.asText() : null;
    }

    private static MalformedInboundEventException malformed(InboundEvent event, String reason) {
        return new MalformedInboundEventException(REVERSAL_REQUESTED + " " + event.eventId() + ": " + reason);
    }
}
