package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.exceptions.messaging.UnroutableEventException;
import ar.edu.utn.frc.tup.p4.services.messaging.AccountingTopic;
import ar.edu.utn.frc.tup.p4.services.messaging.AggregateTopicResolver;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Escenario C.19 del plan con contratos-kafka v3: todo dominio de Accounting
 * publica en accounting.events y el hecho se distingue por eventType.
 */
class AggregateTopicResolverTest {

    private final AggregateTopicResolver resolver = new AggregateTopicResolver();

    @ParameterizedTest(name = "{0} + {1} -> accounting.events")
    @CsvSource({
            "COINS_LEDGER,    BALANCE_CREDITED",
            "COINS_LEDGER,    MOVEMENT_REVERSED",
            "COINS_LEDGER,    COIN_LEDGER_REVERSAL_COMPLETED",
            "LIVES_LEDGER,    LIFE_CREDITED",
            "LIVES_LEDGER,    LIFE_DEBITED",
            "INVENTORY_ITEM,  ITEM_CREDITED",
            "INVENTORY_ITEM,  ITEM_CONSUMED",
            "INVENTORY_ITEM,  ITEM_EQUIP_RESULT",
            "INVENTORY_ITEM,  ITEM_UNEQUIP_RESULT",
            "COIN_HOLD,       HOLD_CREATED",
            "COIN_HOLD,       HOLD_REJECTED",
            "COIN_HOLD,       HOLD_EXPIRED",
            "LIFE_HOLD,       LIFE_HOLD_RELEASED",
            "CHALLENGE,       CHALLENGE_ATTEMPT_RESERVATION_CREATED",
            "CHALLENGE,       LIQUIDATION_REJECTED",
            "PARAMETER_CATALOG, PARAMETER_CATALOG_DECLARED"
    })
    @DisplayName("Todos los agregados publican en el unico topico del dominio")
    void everyAggregateGoesToTheDomainTopic(String aggregateType, String eventType) {
        assertEquals("accounting.events", resolver.resolve(aggregateType, eventType));
    }

    @Test
    @DisplayName("Accounting tiene un solo topico propio, como pide contratos-kafka v3")
    void accountingOwnsASingleTopic() {
        assertEquals(1, AccountingTopic.values().length,
                "un dominio = un topico: otro topico propio lo tendria que crear Tema 11 y rompe el contrato");
        assertEquals("accounting.events", AccountingTopic.ACCOUNTING_EVENTS.topicName());
    }

    @Test
    @DisplayName("Un aggregateType desconocido no se adivina: falla")
    void unknownAggregateTypeFails() {
        assertThrows(UnroutableEventException.class, () -> resolver.resolve("LO_QUE_SEA", "ALGUN_EVENTO"));
    }
}
