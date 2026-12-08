package ar.edu.utn.frc.tup.p4.repositories.messaging;

import java.util.Optional;

/**
 * Contrato de idempotencia compartido por todo el microservicio.
 * Exige una transaccion ya abierta: se une a la del llamador, nunca
 * abre una propia. La secuencia estandar de un listener y el detalle
 * de diseno estan en docs/app_doc/persona-8-entrega-a.md.
 */
public interface ProcessedEventRepository {

    /** Event type allowed to be recorded globally without an organization. */
    String GLOBAL_EVENT_TYPE = "GLOBAL_CONFIGURATION_CHANGED";

    /**
     * Registra el mensaje si no estaba. No lanza excepcion ante duplicado.
     * @param eventId eventId del sobre
     * @param eventType eventType del sobre
     * @param sourceService producer del sobre
     * @return 1 si es la primera vez, 0 si ya se habia procesado
     */
    int registerIfAbsent(String eventId, String eventType, String sourceService);

    /**
     * Guarda la respuesta de un comando ya registrado, en la misma transaccion.
     * @param eventId eventId del sobre
     * @param resultPayload respuesta a reenviar ante reentrega, JSON crudo
     * @return filas actualizadas, 0 si el mensaje nunca se registro
     */
    int saveResultPayload(String eventId, String resultPayload);

    /**
     * Recupera la respuesta ya calculada de un mensaje reentregado.
     * @param eventId eventId del sobre
     * @return la respuesta guardada, o vacio si no guardo ninguna
     */
    Optional<String> findResultPayload(String eventId);
}
