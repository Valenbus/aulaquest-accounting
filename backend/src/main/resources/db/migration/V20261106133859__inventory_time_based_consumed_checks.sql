-- =============================================================================
-- Boost por tiempo (TTL, tpi-accounting#447, PR B): un TTL reservado por un
-- desafio que lo encuentra vencido al cierre pasa a CONSUMED sin gastar cargas
-- (decision D4/D5). Hasta ahora eso no entraba en dos CHECK:
--
--  * chk_inventory_item_transitions_charge exigia, para to_status = CONSUMED,
--    charge_spent = 1 y remaining_uses_after = 0. Un TTL no tiene cargas: su
--    transicion RESOLVED lleva charge_spent = 0 y remaining_uses_after NULL.
--  * chk_inventory_items_consumed exigia remaining_uses = 0. Con NULL daba
--    UNKNOWN y MySQL dejaba pasar la fila por accidente (PR A lo anoto). Aca
--    queda explicito: CONSUMED vale con remaining_uses = 0 (item con cargas) o
--    con remaining_uses NULL y una duracion (TTL).
--
-- En el CHECK de transiciones los IS NOT NULL tambien son explicitos: sin ellos
-- un NULL en remaining_uses_after daba UNKNOWN y pasaba un CONSUMED con carga
-- gastada y sin cuenta de usos. Solo se admite el caso de un TTL: RESOLVED, sin
-- carga gastada y sin remaining_uses_after. El resto del CHECK es el de
-- V20261027120000. No cambia datos ni las tablas espejo (no llevan estos CHECK)
-- ni los triggers. En MySQL el DDL no es transaccional: si falla entre un DROP
-- y su ADD hay que reparar a mano (flyway repair y volver a correr).
-- Version = timestamp real de creacion (skill migraciones-flyway). No edita
-- ninguna migracion ya mergeada.
-- =============================================================================

ALTER TABLE inventory_item_transitions
    DROP CHECK chk_inventory_item_transitions_charge;

ALTER TABLE inventory_item_transitions
    ADD CONSTRAINT chk_inventory_item_transitions_charge CHECK (
        (charge_spent = 0 OR transition_type IN ('RESOLVED', 'RECTIFICATION_SPENT'))
        AND (transition_type <> 'RECTIFICATION_SPENT' OR charge_spent = 1)
        AND (to_status <> 'CONSUMED'
            OR (charge_spent = 1 AND remaining_uses_after IS NOT NULL AND remaining_uses_after = 0)
            OR (transition_type = 'RESOLVED' AND charge_spent = 0 AND remaining_uses_after IS NULL))
        AND (charge_spent = 0
            OR (remaining_uses_after IS NOT NULL AND (to_status = 'CONSUMED' OR remaining_uses_after > 0)))
    );

ALTER TABLE inventory_items
    DROP CHECK chk_inventory_items_consumed;

ALTER TABLE inventory_items
    ADD CONSTRAINT chk_inventory_items_consumed CHECK (
        (status = 'CONSUMED' AND consumed_challenge_id IS NOT NULL
            AND ((remaining_uses IS NOT NULL AND remaining_uses = 0)
                OR (remaining_uses IS NULL AND duration_minutes IS NOT NULL)))
        OR (status <> 'CONSUMED' AND consumed_challenge_id IS NULL)
    );
