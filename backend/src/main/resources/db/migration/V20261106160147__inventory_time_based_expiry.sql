-- =============================================================================
-- Boost por tiempo (TTL, tpi-accounting#447, PR C): el job de vencimiento pasa a
-- CONSUMED un TTL que sigue AVAILABLE o EQUIPPED cuando su expires_datetime ya paso
-- (decision D4). No hay desafio de por medio ni cargas (D5), y eso no entraba en:
--
--  * chk_inventory_items_consumed: exigia consumed_challenge_id NOT NULL. Ahora solo
--    un item con cargas (remaining_uses = 0) lo exige; un TTL (remaining_uses NULL y
--    una duracion) puede llevarlo NULL (vencido por el job) o poblado (vencido al
--    cierre de un intento, PR B).
--  * transition_type: nuevo valor EXPIRED, en la tabla y en su espejo _audit.
--  * chk_inventory_item_transitions_statuses: EXPIRED va de AVAILABLE o EQUIPPED a
--    CONSUMED.
--  * chk_inventory_item_transitions_charge: EXPIRED no gasta carga y no lleva
--    remaining_uses_after (un TTL no tiene cargas). Ramas explicitas con IS NULL / IS
--    NOT NULL: sin ellas un NULL daba UNKNOWN y pasaba.
--  * chk_inventory_item_transitions_challenge: EXPIRED no tiene desafio, igual que
--    ACQUIRED y REVOKED.
--
-- Indice para el job: idx_inventory_items_status_expires (status, expires_datetime).
-- La consulta es status IN ('AVAILABLE','EQUIPPED') AND duration_minutes IS NOT NULL
-- AND is_active AND expires_datetime <= :now ORDER BY expires_datetime, id LIMIT n.
-- Con status como primer campo, MySQL hace un rango por cada estado y solo toca los
-- ya vencidos (un item con cargas tiene expires_datetime NULL y no entra al rango).
-- idx_inventory_items_status solo no sirve: leeria todos los AVAILABLE/EQUIPPED.
--
-- No cambia datos ni columnas: los triggers de INSERT de las tablas espejo copian
-- las mismas columnas y no se recrean. La tabla espejo de items no lleva estos
-- CHECK. En MySQL el DDL no es transaccional: si falla entre un DROP y su ADD hay
-- que reparar a mano (flyway repair y volver a correr).
-- Version = timestamp real de creacion (skill migraciones-flyway). No edita ninguna
-- migracion ya mergeada.
-- =============================================================================

ALTER TABLE inventory_item_transitions
    DROP CHECK chk_inventory_item_transitions_statuses;

ALTER TABLE inventory_item_transitions
    DROP CHECK chk_inventory_item_transitions_charge;

ALTER TABLE inventory_item_transitions
    DROP CHECK chk_inventory_item_transitions_challenge;

ALTER TABLE inventory_item_transitions
    MODIFY COLUMN transition_type
        ENUM('RESERVED','RELEASED','RESOLVED','CHARGE_RESTORED','RECTIFICATION_SPENT','RECTIFICATION_RESTORED',
             'ACQUIRED','REVOKED','EXPIRED') NOT NULL;

ALTER TABLE inventory_item_transitions_audit
    MODIFY COLUMN transition_type
        ENUM('RESERVED','RELEASED','RESOLVED','CHARGE_RESTORED','RECTIFICATION_SPENT','RECTIFICATION_RESTORED',
             'ACQUIRED','REVOKED','EXPIRED') NOT NULL;

ALTER TABLE inventory_item_transitions
    ADD CONSTRAINT chk_inventory_item_transitions_statuses CHECK (
        (transition_type = 'RESERVED' AND from_status = 'EQUIPPED' AND to_status = 'RESERVED')
        OR (transition_type = 'RELEASED' AND from_status = 'RESERVED'
            AND to_status IN ('AVAILABLE','EQUIPPED'))
        OR (transition_type = 'RESOLVED' AND from_status = 'RESERVED'
            AND to_status IN ('AVAILABLE','EQUIPPED','CONSUMED'))
        OR (transition_type IN ('CHARGE_RESTORED', 'RECTIFICATION_RESTORED')
            AND (from_status = to_status OR (from_status = 'CONSUMED' AND to_status = 'AVAILABLE')))
        OR (transition_type = 'RECTIFICATION_SPENT' AND from_status IN ('AVAILABLE','EQUIPPED','RESERVED')
            AND to_status IN (from_status, 'CONSUMED'))
        OR (transition_type = 'ACQUIRED' AND from_status IS NULL AND to_status = 'AVAILABLE')
        OR (transition_type = 'REVOKED' AND from_status IN ('AVAILABLE','EQUIPPED') AND to_status = 'REVOKED')
        OR (transition_type = 'EXPIRED' AND from_status IN ('AVAILABLE','EQUIPPED') AND to_status = 'CONSUMED')
    ),
    ADD CONSTRAINT chk_inventory_item_transitions_charge CHECK (
        (charge_spent = 0 OR transition_type IN ('RESOLVED', 'RECTIFICATION_SPENT'))
        AND (transition_type <> 'RECTIFICATION_SPENT' OR charge_spent = 1)
        AND (transition_type <> 'EXPIRED' OR (charge_spent = 0 AND remaining_uses_after IS NULL))
        AND (to_status <> 'CONSUMED'
            OR (charge_spent = 1 AND remaining_uses_after IS NOT NULL AND remaining_uses_after = 0)
            OR (transition_type IN ('RESOLVED', 'EXPIRED') AND charge_spent = 0 AND remaining_uses_after IS NULL))
        AND (charge_spent = 0
            OR (remaining_uses_after IS NOT NULL AND (to_status = 'CONSUMED' OR remaining_uses_after > 0)))
    ),
    ADD CONSTRAINT chk_inventory_item_transitions_challenge CHECK (
        (transition_type IN ('ACQUIRED', 'REVOKED', 'EXPIRED')) = (challenge_id IS NULL)
    );

ALTER TABLE inventory_items
    DROP CHECK chk_inventory_items_consumed;

ALTER TABLE inventory_items
    ADD CONSTRAINT chk_inventory_items_consumed CHECK (
        (status = 'CONSUMED'
            AND ((remaining_uses IS NOT NULL AND remaining_uses = 0 AND consumed_challenge_id IS NOT NULL)
                OR (remaining_uses IS NULL AND duration_minutes IS NOT NULL)))
        OR (status <> 'CONSUMED' AND consumed_challenge_id IS NULL)
    );

ALTER TABLE inventory_items
    ADD KEY idx_inventory_items_status_expires (status, expires_datetime);
