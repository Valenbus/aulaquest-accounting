package ar.edu.utn.frc.tup.p4.services.messaging;

import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import java.util.Set;

// En un topico compartido cada mensaje le llega a un solo listener del grupo:
// dos @KafkaListener sobre el mismo topico se reparten las particiones y cada
// uno pierde la mitad de los eventos. Por eso los dominios no escuchan Kafka:
// implementan esta interfaz e InboundEventDispatcher les entrega lo suyo.
/**
 * Lo que un dominio de Accounting atiende de un topico de entrada.
 * La idempotencia (registerIfAbsent) y la transaccion son del handler.
 */
public interface InboundEventHandler {

    /**
     * Topico del que llegan los eventos que atiende.
     * @return nombre del topico, por ejemplo accounting.events
     */
    String topic();

    /**
     * Tipos de evento que atiende en ese topico. El resto se ignora.
     * @return eventType que atiende; dos handlers no pueden repetir uno
     */
    Set<String> eventTypes();

    /**
     * Procesa un evento con el sobre ya validado. Si el payload no se puede
     * leer, lanza MalformedInboundEventException y el mensaje va al DLT.
     * @param event evento de uno de los tipos declarados
     */
    void handle(InboundEvent event);

    /**
     * Avisa que el evento agoto los reintentos por una falla tecnica y ya esta
     * en el DLT. Un handler lo implementa para contestarle a quien espera una
     * respuesta; por defecto no hace nada.
     * @param event evento con el sobre ya validado
     * @param cause ultima falla tecnica
     */
    default void onRetriesExhausted(InboundEvent event, Exception cause) {
        // Sin respuesta a quien lo mando: el mensaje solo queda en el DLT.
    }
}
