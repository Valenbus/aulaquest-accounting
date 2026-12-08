-- =============================================================================
-- INVENTORY_ITEM_TRANSITIONS: CHARGE_RESTORED
-- La reversion de un intento ya liquidado (CHALLENGE_REVERSED) devuelve las cargas que
-- el intento gasto. Cada carga devuelta queda como una fila CHARGE_RESTORED, con
-- charge_spent = 0: la fila RESOLVED original no se toca (la tabla es append-only).
-- Un item vuelve de CONSUMED a AVAILABLE, o conserva el estado que tenia (por ejemplo
-- RESERVED por un intento posterior): from_status = to_status. REVOKED no figura: un item
-- revocado no recupera la carga.
-- La conciliacion de cargas pasa a ser: max_charges - remaining_uses
--   = SUM(charge_spent) - (cantidad de filas CHARGE_RESTORED).
-- Los CHECK de cargas y de remaining_uses_after siguen valiendo con charge_spent = 0 (el de
-- cargas se recrea igual, porque nombra transition_type); el UNIQUE
-- (item_id, challenge_id, transition_type) garantiza una sola devolucion por item e intento.
-- Sin backfill: no hay datos que migrar.
-- =============================================================================
ALTER TABLE inventory_item_transitions
    DROP CHECK chk_inventory_item_transitions_statuses;

ALTER TABLE inventory_item_transitions
    DROP CHECK chk_inventory_item_transitions_charge;

ALTER TABLE inventory_item_transitions
    MODIFY COLUMN transition_type ENUM('RESERVED','RELEASED','RESOLVED','CHARGE_RESTORED') NOT NULL;

ALTER TABLE inventory_item_transitions
    ADD CONSTRAINT chk_inventory_item_transitions_statuses CHECK (
        (transition_type = 'RESERVED' AND from_status = 'EQUIPPED' AND to_status = 'RESERVED')
        OR (transition_type = 'RELEASED' AND from_status = 'RESERVED' AND to_status = 'AVAILABLE')
        OR (transition_type = 'RESOLVED' AND from_status = 'RESERVED'
            AND to_status IN ('AVAILABLE','CONSUMED'))
        OR (transition_type = 'CHARGE_RESTORED'
            AND (from_status = to_status OR (from_status = 'CONSUMED' AND to_status = 'AVAILABLE')))
    );

ALTER TABLE inventory_item_transitions
    ADD CONSTRAINT chk_inventory_item_transitions_charge CHECK (
        (charge_spent = 0 OR transition_type = 'RESOLVED')
        AND (to_status <> 'CONSUMED' OR (charge_spent = 1 AND remaining_uses_after = 0))
        AND (charge_spent = 0 OR to_status = 'CONSUMED' OR remaining_uses_after > 0)
    );

ALTER TABLE inventory_item_transitions_audit
    MODIFY COLUMN transition_type ENUM('RESERVED','RELEASED','RESOLVED','CHARGE_RESTORED') NOT NULL;
