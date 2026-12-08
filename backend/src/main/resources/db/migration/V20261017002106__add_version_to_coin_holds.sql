-- =============================================================================
-- coin_holds.entity_version: control optimista (@Version) de CoinHoldEntity,
-- pedido en la review de la PR #31. Se suma al lock pesimista, no lo reemplaza:
-- toda escritura sigue bloqueando la cuenta y despues el hold.
-- Version = timestamp real de creacion (skill migraciones-flyway). No edita V5,
-- V9 ni V10, que ya estan mergeadas: las completa.
--
-- Se llama entity_version y no version: coin_holds_audit ya tiene su propia
-- columna version (la PK del espejo), que es otra cosa.
-- Las filas existentes arrancan en 0 (DEFAULT), igual que una fila nueva.
--
-- Va tambien en la tabla espejo, y los dos triggers se recrean porque listan las
-- columnas una por una (V10). En MySQL el DDL no es transaccional: si la migracion
-- falla entre un DROP y su CREATE, hay que repararla a mano (flyway repair y volver
-- a correr). Entre esas dos sentencias hay una ventana minima en que un cambio de
-- coin_holds no queda auditado. Es el mismo patron que V12 y
-- V20261004172124__outbox_events_traceparent.sql.
-- =============================================================================
ALTER TABLE coin_holds
    ADD COLUMN entity_version BIGINT NOT NULL DEFAULT 0 AFTER release_reason;

ALTER TABLE coin_holds_audit
    ADD COLUMN entity_version BIGINT NOT NULL AFTER release_reason;

DROP TRIGGER trg_coin_holds_ai;

DROP TRIGGER trg_coin_holds_au;

DELIMITER $$

CREATE TRIGGER trg_coin_holds_ai AFTER INSERT ON coin_holds
FOR EACH ROW
BEGIN
    INSERT INTO coin_holds_audit
        (id, account_id, student_id, course_id, order_id, order_type, amount, status, expires_at,
         release_reason, entity_version,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.student_id, NEW.course_id, NEW.order_id, NEW.order_type, NEW.amount,
         NEW.status, NEW.expires_at, NEW.release_reason, NEW.entity_version,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

CREATE TRIGGER trg_coin_holds_au AFTER UPDATE ON coin_holds
FOR EACH ROW
BEGIN
    INSERT INTO coin_holds_audit
        (id, account_id, student_id, course_id, order_id, order_type, amount, status, expires_at,
         release_reason, entity_version,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.student_id, NEW.course_id, NEW.order_id, NEW.order_type, NEW.amount,
         NEW.status, NEW.expires_at, NEW.release_reason, NEW.entity_version,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

DELIMITER ;
