-- =============================================================================
-- Un intento anulado devuelve el item RESERVED a la fila donde estaba equipado,
-- no solo a AVAILABLE. El CHECK de V20261023200200 solo permitia RELEASED con
-- to_status AVAILABLE; se amplia a AVAILABLE o EQUIPPED sin tocar los demas
-- tipos. No cambia datos ni la tabla espejo (no tiene este CHECK).
-- Version = timestamp real de creacion; V20261023200200 ya esta mergeada y no
-- se edita.
-- =============================================================================

ALTER TABLE inventory_item_transitions
    DROP CHECK chk_inventory_item_transitions_statuses;

ALTER TABLE inventory_item_transitions
    ADD CONSTRAINT chk_inventory_item_transitions_statuses CHECK (
        (transition_type = 'RESERVED' AND from_status = 'EQUIPPED' AND to_status = 'RESERVED')
        OR (transition_type = 'RELEASED' AND from_status = 'RESERVED'
            AND to_status IN ('AVAILABLE','EQUIPPED'))
        OR (transition_type = 'RESOLVED' AND from_status = 'RESERVED'
            AND to_status IN ('AVAILABLE','CONSUMED'))
        OR (transition_type IN ('CHARGE_RESTORED', 'RECTIFICATION_RESTORED')
            AND (from_status = to_status OR (from_status = 'CONSUMED' AND to_status = 'AVAILABLE')))
        OR (transition_type = 'RECTIFICATION_SPENT' AND from_status IN ('AVAILABLE','EQUIPPED')
            AND to_status IN (from_status, 'CONSUMED'))
        OR (transition_type = 'ACQUIRED' AND from_status IS NULL AND to_status = 'AVAILABLE')
        OR (transition_type = 'REVOKED' AND from_status IN ('AVAILABLE','EQUIPPED') AND to_status = 'REVOKED')
    );
