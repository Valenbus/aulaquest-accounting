package ar.edu.utn.frc.tup.p4.services.messaging;

import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCommandType;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinReversalEventType;
import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundEventType;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

// Solo comandos y eventos que otros equipos NOS mandan. Las respuestas que
// Accounting publica en accounting.events no van: vuelven por el mismo topico
// y se ignoran a proposito. OwnedInboundTypesTest compara este catalogo con
// lo que declaran los handlers, para que no se desfase.
/**
 * Catalogo de los eventType de entrada que Accounting sabe atender, por
 * topico. Distingue un tipo propio con el handler apagado de uno ajeno.
 */
public final class OwnedInboundTypes {

    /** Tipos de entrada por topico. */
    private static final Map<String, Set<String>> BY_TOPIC = Map.of(
            AccountingTopic.ACCOUNTING_EVENTS.topicName(), accountingEvents(),
            InboundTopic.MARKET_EVENTS.topicName(),
            Set.of("ITEM_CONFIRMED", "CHEST_REWARD_CREDIT", "LIFE_PURCHASE_CONFIRMED"),
            InboundTopic.CHALLENGES_EVENTS.topicName(),
            Set.of("CHALLENGE_COMPLETED", "CHALLENGE_ABORTED", "CHALLENGE_REVERSED",
                    "CHALLENGE_RESULT_RECTIFIED"));

    // Comandos de funciones retiradas: ya no tienen handler, pero uno que llegue
    // tarde va al DLT (TYPE_RETIRED) en vez de perderse. Fuera de BY_TOPIC para
    // que OwnedInboundTypesTest no les pida handler.
    /** Tipos retirados por topico. */
    private static final Map<String, Set<String>> RETIRED_BY_TOPIC = Map.of(
            AccountingTopic.ACCOUNTING_EVENTS.topicName(), Set.of("GAME_PAYOUT_CREDIT"));

    private OwnedInboundTypes() {
    }

    /**
     * Indica si un eventType es un comando de entrada de Accounting en ese topico.
     * @param topic topico del que llego
     * @param eventType tipo leido del sobre, puede ser null
     * @return true si Accounting lo atiende cuando su handler esta activo
     */
    public static boolean owns(String topic, String eventType) {
        return eventType != null && BY_TOPIC.getOrDefault(topic, Set.of()).contains(eventType);
    }

    /**
     * Indica si un eventType es un comando de una funcion retirada en ese topico.
     * @param topic topico del que llego
     * @param eventType tipo leido del sobre, puede ser null
     * @return true si Accounting lo atendia y la funcion se retiro
     */
    public static boolean retired(String topic, String eventType) {
        return eventType != null && RETIRED_BY_TOPIC.getOrDefault(topic, Set.of()).contains(eventType);
    }

    /**
     * Todo el catalogo, para compararlo con los handlers.
     * @return los tipos por topico, sin modificar
     */
    public static Map<String, Set<String>> all() {
        return BY_TOPIC;
    }

    private static Set<String> accountingEvents() {
        Set<String> types = new HashSet<>(Arrays.stream(CoinHoldCommandType.values())
                .map(Enum::name).collect(Collectors.toSet()));
        types.add(CoinReversalEventType.COIN_LEDGER_REVERSAL_REQUESTED.name());
        types.add(PurchaseRefundEventType.PURCHASE_REFUND_REQUESTED.name());
        types.add("COLLECTIVE_PURCHASE_CONFIRM_REQUESTED");
        types.add("ITEM_EQUIP_REQUESTED");
        types.add("ITEM_UNEQUIP_REQUESTED");
        types.add("ITEM_REVOKE_REQUESTED");
        return Set.copyOf(types);
    }
}
