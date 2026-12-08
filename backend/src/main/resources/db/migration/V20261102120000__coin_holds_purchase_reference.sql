-- =============================================================================
-- coin_holds.offer_id y coin_holds.credits_quantity (issue #434, contrato B8 de
-- Mercado y LLM para vender Creditos de IA).
-- Mercado los manda como campos opcionales de HOLD_CREATE_REQUESTED y LLM los lee
-- en GET /holds para comprobar que el hold corresponde a la compra. Accounting
-- los guarda como datos opacos: no los interpreta ni calcula nada con ellos.
-- NULL en los holds que no los traen (todos los anteriores a este cambio, y las
-- ordenes que no son de Creditos de IA). Cuando vienen, los dos son validos por
-- separado: offer_id no vacio de hasta 64 caracteres, credits_quantity > 0.
-- Se fijan al crear el hold y no cambian (la entidad no los actualiza).
--
-- Van tambien en la tabla espejo, y los dos triggers se recrean porque listan las
-- columnas una por una (V20261017002106). En MySQL el DDL no es transaccional: si
-- la migracion falla entre un DROP y su CREATE, hay que repararla a mano (flyway
-- repair y volver a correr). Entre esas dos sentencias hay una ventana minima en
-- que un cambio de coin_holds no queda auditado. Es el mismo patron que
-- V20261017002106__add_version_to_coin_holds.sql.
-- =============================================================================
ALTER TABLE coin_holds
    ADD COLUMN offer_id VARCHAR(64) NULL AFTER release_reason,
    ADD COLUMN credits_quantity INT NULL AFTER offer_id,
    ADD CONSTRAINT chk_coin_holds_offer_id CHECK (offer_id IS NULL OR CHAR_LENGTH(TRIM(offer_id)) > 0),
    ADD CONSTRAINT chk_coin_holds_credits_quantity CHECK (credits_quantity IS NULL OR credits_quantity > 0);

ALTER TABLE coin_holds_audit
    ADD COLUMN offer_id VARCHAR(64) NULL AFTER release_reason,
    ADD COLUMN credits_quantity INT NULL AFTER offer_id;

DROP TRIGGER trg_coin_holds_ai;

DROP TRIGGER trg_coin_holds_au;

DELIMITER $$

CREATE TRIGGER trg_coin_holds_ai AFTER INSERT ON coin_holds
FOR EACH ROW
BEGIN
    INSERT INTO coin_holds_audit
        (id, account_id, student_id, course_id, order_id, order_type, amount, status, expires_at,
         release_reason, offer_id, credits_quantity, entity_version,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.student_id, NEW.course_id, NEW.order_id, NEW.order_type, NEW.amount,
         NEW.status, NEW.expires_at, NEW.release_reason, NEW.offer_id, NEW.credits_quantity, NEW.entity_version,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

CREATE TRIGGER trg_coin_holds_au AFTER UPDATE ON coin_holds
FOR EACH ROW
BEGIN
    INSERT INTO coin_holds_audit
        (id, account_id, student_id, course_id, order_id, order_type, amount, status, expires_at,
         release_reason, offer_id, credits_quantity, entity_version,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.student_id, NEW.course_id, NEW.order_id, NEW.order_type, NEW.amount,
         NEW.status, NEW.expires_at, NEW.release_reason, NEW.offer_id, NEW.credits_quantity, NEW.entity_version,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

DELIMITER ;
