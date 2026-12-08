-- =============================================================================
-- outbox_events.traceparent (sprint 2, A1.1: traza por Kafka).
-- Traza W3C del trabajo que escribio la fila (un pedido HTTP o un mensaje de
-- Kafka). El relay la manda como header `traceparent` del mensaje, asi la traza
-- sobrevive el salto por el bus (contratos-kafka de Tema 11, tpi-notifications#56).
-- NULL cuando no habia traza valida: un job, o un pedido sin traceparent W3C.
-- 55 es el largo fijo del traceparent que acepta TraceContext; nunca se guarda
-- un valor que no valido, asi un header basura no puede romper la transaccion.
-- Va tambien en la tabla espejo, y el trigger de INSERT se recrea porque lista
-- las columnas una por una (V10). outbox_events no tiene trigger de UPDATE (V12).
-- En MySQL el DDL no es transaccional: si la migracion falla entre el DROP y el
-- CREATE del trigger, hay que repararla a mano (flyway repair y volver a correr).
-- Entre esas dos sentencias hay una ventana minima en que un INSERT en el outbox
-- no queda auditado. Es el mismo patron que V12.
-- =============================================================================
ALTER TABLE outbox_events
    ADD COLUMN traceparent VARCHAR(55) NULL AFTER payload;

ALTER TABLE outbox_events_audit
    ADD COLUMN traceparent VARCHAR(55) NULL AFTER payload;

DROP TRIGGER trg_outbox_events_ai;

DELIMITER $$

CREATE TRIGGER trg_outbox_events_ai AFTER INSERT ON outbox_events
FOR EACH ROW
BEGIN
    INSERT INTO outbox_events_audit
        (id, event_id, aggregate_type, aggregate_id, partition_key, event_type, payload, traceparent,
         published_at, created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.event_id, NEW.aggregate_type, NEW.aggregate_id, NEW.partition_key, NEW.event_type,
         NEW.payload, NEW.traceparent, NEW.published_at, NEW.created_datetime, NEW.created_user,
         NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

DELIMITER ;
