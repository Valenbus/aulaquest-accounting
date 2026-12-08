-- =============================================================================
-- Cierre tardio despues de una reserva trabada (issue #588).
-- Version = timestamp real de creacion (skill migraciones-flyway). No edita
-- migraciones anteriores: suelta y vuelve a crear los dos CHECK que cambian.
--
-- Un CHALLENGE_COMPLETED que llega despues de que StaleReservationReleaseJob libero
-- el hold de vida (RELEASED con STALE_RESERVATION) se liquida igual:
--
--  * lives_ledgers: un desaprobado asienta CHALLENGE_DEDUCT sin un hold PENDING. Si
--    al alumno no le queda una vida libre (0 vidas, o todas reservadas por otros
--    intentos), el asiento vale 0 y la perdida cuenta igual, como
--    CHALLENGE_LOSS_ADJUSTMENT_DEBIT. Por eso CHALLENGE_DEDUCT pasa de exigir -1 a
--    admitir -1 o 0. Un cierre normal sigue escribiendo -1 (lo controla la fabrica
--    de la entidad). No hay tabla espejo que tocar: el CHECK solo vive en la base.
--
--  * inventory_item_transitions: los items que el intento habia reservado ya volvieron
--    a su fila con la liberacion. El cierre tardio los resuelve con una fila RESOLVED,
--    como un cierre normal, para que la reversion y la rectificacion lean lo mismo;
--    pero el item ya no sale de RESERVED: sale del estado en que esta (AVAILABLE o
--    EQUIPPED) y queda igual o, si gasto su ultima carga, CONSUMED. Uno RESERVED por
--    otro intento solo deja fila si el cierre le gasto una carga: queda RESERVED si le
--    quedan, o CONSUMED con la ultima. Un RESOLVED de RESERVED a RESERVED sin carga
--    gastada se sigue rechazando: en un cierre normal seria un error. El resto del
--    CHECK no cambia.
--
-- Agregar un CHECK reconstruye la tabla y frena sus escrituras mientras dura. Si la
-- migracion falla entre un DROP y su ADD, la tabla queda sin ese CHECK hasta
-- recuperarla: ver docs/runbooks/migracion-fallida.md.
-- El esquema H2 de inventario (db/inventory/h2/001_inventory_items.sql) copia el
-- CHECK de transiciones en la misma PR.
-- =============================================================================
ALTER TABLE lives_ledgers
    DROP CHECK chk_lives_ledgers_quantity_sign;

ALTER TABLE lives_ledgers
    ADD CONSTRAINT chk_lives_ledgers_quantity_sign CHECK (
        (movement_type = 'CHALLENGE_RECOVERY_CREDIT' AND quantity = 1)
        OR (movement_type = 'CHALLENGE_DEDUCT' AND quantity IN (-1, 0))
        OR (movement_type IN ('LIFE_PURCHASE_CREDIT', 'INITIAL_CREDIT') AND quantity >= 0)
        OR (movement_type = 'CHALLENGE_LOSS_ADJUSTMENT_DEBIT' AND quantity IN (-1, 0))
        OR (movement_type IN ('CHALLENGE_LOSS_ADJUSTMENT_CREDIT', 'CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT')
            AND quantity IN (0, 1))
        OR (movement_type = 'CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT' AND quantity = -1)
        OR movement_type = 'LIFE_REVERSAL'
    );

ALTER TABLE inventory_item_transitions
    DROP CHECK chk_inventory_item_transitions_statuses;

ALTER TABLE inventory_item_transitions
    ADD CONSTRAINT chk_inventory_item_transitions_statuses CHECK (
        (transition_type = 'RESERVED' AND from_status = 'EQUIPPED' AND to_status = 'RESERVED')
        OR (transition_type = 'RELEASED' AND from_status = 'RESERVED'
            AND to_status IN ('AVAILABLE','EQUIPPED'))
        OR (transition_type = 'RESOLVED' AND from_status = 'RESERVED'
            AND to_status IN ('AVAILABLE','EQUIPPED','CONSUMED'))
        OR (transition_type = 'RESOLVED' AND from_status IN ('AVAILABLE','EQUIPPED')
            AND to_status IN (from_status, 'CONSUMED'))
        OR (transition_type = 'RESOLVED' AND from_status = 'RESERVED' AND to_status = 'RESERVED'
            AND charge_spent = 1)
        OR (transition_type IN ('CHARGE_RESTORED', 'RECTIFICATION_RESTORED')
            AND (from_status = to_status OR (from_status = 'CONSUMED' AND to_status = 'AVAILABLE')))
        OR (transition_type = 'RECTIFICATION_SPENT' AND from_status IN ('AVAILABLE','EQUIPPED','RESERVED')
            AND to_status IN (from_status, 'CONSUMED'))
        OR (transition_type = 'ACQUIRED' AND from_status IS NULL AND to_status = 'AVAILABLE')
        OR (transition_type = 'REVOKED' AND from_status IN ('AVAILABLE','EQUIPPED') AND to_status = 'REVOKED')
        OR (transition_type = 'EXPIRED' AND from_status IN ('AVAILABLE','EQUIPPED') AND to_status = 'CONSUMED')
    );
