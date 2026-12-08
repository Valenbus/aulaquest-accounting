-- =============================================================================
-- Life holds sin vencimiento por tiempo (issue #97).
-- Un life_hold PENDING solo sale de ese estado por un evento de Motor
-- (CHALLENGE_COMPLETED o CHALLENGE_ABORTED) o por la baja de la cuenta:
-- desaparecen expires_at, su índice y el motivo TTL_EXPIRED, y el motivo de la
-- anulación de Motor pasa a llamarse CHALLENGE_ABORTED, como el evento.
-- V6, V9 y V10 ya están mergeadas: no se editan (ver skill migraciones-flyway).
-- El orden importa:
--   1. ENUM ampliado con CHALLENGE_ABORTED, en la tabla y en su espejo, para que
--      el UPDATE siguiente (y su fila de auditoría) puedan escribirlo.
--   2. Filas con TTL_EXPIRED o CHALLENGE_CANCELLED -> CHALLENGE_ABORTED. El
--      trigger de V10 todavía está y deja registrado el cambio en la auditoría.
--      last_updated_datetime se conserva a mano: la columna tiene ON UPDATE
--      CURRENT_TIMESTAMP(6) (V6) y, sin esto, la fecha de liberación de cada hold
--      convertido pasaría a ser la de la migración. Costo asumido: la fila que el
--      trigger inserta por este UPDATE lleva esa fecha vieja y el usuario de
--      sistema como last_updated_user.
--   3. Las filas viejas de life_holds_audit también, porque el espejo mantiene los
--      mismos valores que la tabla (pedido de la #97, y SchemaConformanceTest R08
--      exige el mismo column_type en las dos). Es una reescritura de historia de
--      auditoría hecha a propósito: después de esta migración no queda forma de
--      distinguir un hold vencido por TTL de uno anulado por Motor. La fecha y el
--      resto de cada fila de auditoría no cambian (life_holds_audit no tiene
--      ON UPDATE).
--   4. ENUM final; en modo estricto falla si quedó algún valor viejo.
--   5. Triggers abajo, columna e índice afuera y triggers de nuevo sin expires_at.
--      DROP TRIGGER IF EXISTS, para que un reintento después de un fallo parcial
--      (MySQL no revierte DDL) no se corte ahí. No lo hace del todo reintentable:
--      DROP INDEX no tiene IF EXISTS en MySQL 8.0.
-- =============================================================================

ALTER TABLE life_holds
    MODIFY release_reason ENUM('CHALLENGE_APPROVED','SHIELD_APPLIED','TTL_EXPIRED','ACCOUNT_DEACTIVATED',
        'CHALLENGE_CANCELLED','CHALLENGE_ABORTED') NULL;

ALTER TABLE life_holds_audit
    MODIFY release_reason ENUM('CHALLENGE_APPROVED','SHIELD_APPLIED','TTL_EXPIRED','ACCOUNT_DEACTIVATED',
        'CHALLENGE_CANCELLED','CHALLENGE_ABORTED') NULL;

-- Usuario de sistema (SystemActor.SYSTEM_USER_ID): no hay una persona detrás.
UPDATE life_holds
SET release_reason = 'CHALLENGE_ABORTED',
    last_updated_user = '00000000-0000-0000-0000-000000000000',
    last_updated_datetime = last_updated_datetime
WHERE release_reason IN ('TTL_EXPIRED', 'CHALLENGE_CANCELLED');

UPDATE life_holds_audit
SET release_reason = 'CHALLENGE_ABORTED'
WHERE release_reason IN ('TTL_EXPIRED', 'CHALLENGE_CANCELLED');

ALTER TABLE life_holds
    MODIFY release_reason ENUM('CHALLENGE_APPROVED','SHIELD_APPLIED','ACCOUNT_DEACTIVATED','CHALLENGE_ABORTED') NULL;

ALTER TABLE life_holds_audit
    MODIFY release_reason ENUM('CHALLENGE_APPROVED','SHIELD_APPLIED','ACCOUNT_DEACTIVATED','CHALLENGE_ABORTED') NULL;

DROP TRIGGER IF EXISTS trg_life_holds_ai;
DROP TRIGGER IF EXISTS trg_life_holds_au;

ALTER TABLE life_holds
    DROP INDEX idx_life_holds_status_expires,
    DROP COLUMN expires_at;

ALTER TABLE life_holds_audit
    DROP COLUMN expires_at;

DELIMITER $$

CREATE TRIGGER trg_life_holds_ai AFTER INSERT ON life_holds
FOR EACH ROW
BEGIN
    INSERT INTO life_holds_audit
        (id, account_id, student_id, course_id, challenge_id, quantity, status, release_reason,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.student_id, NEW.course_id, NEW.challenge_id, NEW.quantity, NEW.status,
         NEW.release_reason, NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime,
         NEW.last_updated_user, NEW.is_active);
END$$

CREATE TRIGGER trg_life_holds_au AFTER UPDATE ON life_holds
FOR EACH ROW
BEGIN
    INSERT INTO life_holds_audit
        (id, account_id, student_id, course_id, challenge_id, quantity, status, release_reason,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.student_id, NEW.course_id, NEW.challenge_id, NEW.quantity, NEW.status,
         NEW.release_reason, NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime,
         NEW.last_updated_user, NEW.is_active);
END$$

DELIMITER ;
