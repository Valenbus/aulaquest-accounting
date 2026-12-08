-- MSG-08 de #523, revision de #540: desde cuando una fila del outbox esta pendiente.
-- La antiguedad del pendiente mas viejo y el lag de publicacion se median desde
-- created_datetime, que un reenvio conserva, y despues desde last_updated_datetime,
-- que cualquier UPDATE de la fila reinicia (por ejemplo, una correccion a mano de
-- organization_id). Una columna propia la escriben solo el alta y el rearmado de
-- un reenvio (rearmOrReinsert), cuando la fila vuelve a quedar pendiente.
--
-- El trigger de auditoria enumera sus columnas, asi que se recrea para copiarla.
-- outbox_events no tiene trigger de UPDATE (V12): el backfill no deja filas de
-- auditoria. MySQL no tiene DDL transaccional; si la migracion falla despues de
-- borrar el trigger, hay que recrearlo antes de reintentarla.

DROP TRIGGER trg_outbox_events_ai;

ALTER TABLE outbox_events
    ADD COLUMN pending_since_datetime DATETIME(6) NULL AFTER published_at;

-- Una fila existente estuvo pendiente desde su alta: el mismo valor que se usaba antes.
UPDATE outbox_events
SET pending_since_datetime = created_datetime,
    last_updated_datetime = last_updated_datetime;

ALTER TABLE outbox_events
    MODIFY COLUMN pending_since_datetime DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6);

ALTER TABLE outbox_events_audit
    ADD COLUMN pending_since_datetime DATETIME(6) NULL AFTER published_at;

DELIMITER $$

CREATE TRIGGER trg_outbox_events_ai AFTER INSERT ON outbox_events
FOR EACH ROW
BEGIN
    INSERT INTO outbox_events_audit
        (id, event_id, organization_id, aggregate_type, aggregate_id, partition_key, event_type, payload,
         traceparent, published_at, pending_since_datetime, created_datetime, created_user,
         last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.event_id, NEW.organization_id, NEW.aggregate_type, NEW.aggregate_id, NEW.partition_key,
         NEW.event_type, NEW.payload, NEW.traceparent, NEW.published_at, NEW.pending_since_datetime,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user,
         NEW.is_active);
END$$

DELIMITER ;
