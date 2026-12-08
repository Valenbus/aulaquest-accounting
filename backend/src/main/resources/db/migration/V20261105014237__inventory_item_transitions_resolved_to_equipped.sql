-- =============================================================================
-- Un item que no se gasta en un desafio vuelve a la fila donde estaba equipado
-- (decision del equipo, 2026-10-27), tambien cuando se gasta y le quedan cargas.
-- El CHECK de V20261102132000 ya permitia RELEASED a EQUIPPED; aca se amplia
-- RESOLVED a AVAILABLE, EQUIPPED o CONSUMED sin tocar los demas tipos. AVAILABLE
-- queda para un item reservado sin fila y para las filas historicas. No cambia
-- datos ni la tabla espejo (no tiene este CHECK).
-- Version = timestamp real de creacion; V20261102132000 ya esta mergeada y no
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
            AND to_status IN ('AVAILABLE','EQUIPPED','CONSUMED'))
        OR (transition_type IN ('CHARGE_RESTORED', 'RECTIFICATION_RESTORED')
            AND (from_status = to_status OR (from_status = 'CONSUMED' AND to_status = 'AVAILABLE')))
        OR (transition_type = 'RECTIFICATION_SPENT' AND from_status IN ('AVAILABLE','EQUIPPED')
            AND to_status IN (from_status, 'CONSUMED'))
        OR (transition_type = 'ACQUIRED' AND from_status IS NULL AND to_status = 'AVAILABLE')
        OR (transition_type = 'REVOKED' AND from_status IN ('AVAILABLE','EQUIPPED') AND to_status = 'REVOKED')
    );
