package ar.edu.utn.frc.tup.p4.services.messaging;

import ar.edu.utn.frc.tup.p4.exceptions.messaging.UnroutableEventException;
import java.util.Set;
import lombok.NoArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Valida la clave de ruteo de cada evento que publica Accounting y devuelve su
 * topico. Desde contratos-kafka v3 todos van a accounting.events, pero un
 * agregado desconocido no se adivina: falla, la fila no se escribe y el error
 * queda visible en la transaccion de quien la quiso escribir.
 */
@Component
@NoArgsConstructor
public class AggregateTopicResolver implements TopicResolver {

    /** Clave de ruteo del ledger de monedas. */
    public static final String AGGREGATE_COINS_LEDGER = "COINS_LEDGER";

    /** Clave de ruteo del ledger de vidas. */
    public static final String AGGREGATE_LIVES_LEDGER = "LIVES_LEDGER";

    /** Clave de ruteo de las reservas de monedas de Mercado. */
    public static final String AGGREGATE_COIN_HOLD = "COIN_HOLD";

    /** Clave de ruteo de las reservas de vidas durante un desafio. */
    public static final String AGGREGATE_LIFE_HOLD = "LIFE_HOLD";

    /** Clave de ruteo de las instancias de items del inventario. */
    public static final String AGGREGATE_INVENTORY_ITEM = "INVENTORY_ITEM";

    /** Clave de ruteo de la reserva y liquidacion de desafios. */
    public static final String AGGREGATE_CHALLENGE = "CHALLENGE";

    /** Clave de ruteo del catalogo de parametros que Accounting declara a Backoffice. */
    public static final String AGGREGATE_PARAMETER_CATALOG = "PARAMETER_CATALOG";

    /** Agregados que pueden escribir en el outbox. */
    private static final Set<String> KNOWN_AGGREGATES = Set.of(
            AGGREGATE_COINS_LEDGER, AGGREGATE_LIVES_LEDGER, AGGREGATE_INVENTORY_ITEM,
            AGGREGATE_COIN_HOLD, AGGREGATE_LIFE_HOLD, AGGREGATE_CHALLENGE, AGGREGATE_PARAMETER_CATALOG);

    /**
     * {@inheritDoc}
     */
    @Override
    public String resolve(String aggregateType, String eventType) {
        if (!KNOWN_AGGREGATES.contains(aggregateType)) {
            throw new UnroutableEventException(aggregateType, eventType);
        }
        return AccountingTopic.ACCOUNTING_EVENTS.topicName();
    }
}
