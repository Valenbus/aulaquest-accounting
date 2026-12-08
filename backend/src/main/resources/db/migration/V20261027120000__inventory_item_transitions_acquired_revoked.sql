-- =============================================================================
-- INVENTORY_ITEM_TRANSITIONS: compra (ACQUIRED) y revocacion (REVOKED)
-- La tabla pasa a ser el ledger de items: ademas de lo que hace un desafio, registra
-- cuando un item entra al inventario (ITEM_CONFIRMED de Mercado) y cuando Mercado lo
-- revoca (ITEM_REVOKE_REQUESTED). Es lo que lee el historial de movimientos de items
-- del alumno (GET .../accounts/me/items-movements).
-- Las migraciones anteriores ya estan mergeadas: no se editan, se completan.
--
--   ACQUIRED  from_status NULL -> AVAILABLE, sin desafio, remaining_uses_after = max_charges.
--   REVOKED   AVAILABLE o EQUIPPED -> REVOKED, sin desafio.
-- Equipar y desequipar siguen sin registrarse: no mueven valor.
--
-- challenge_id pasa a NULL solo en esos dos tipos (CHECK). Las lecturas existentes filtran
-- por challenge_id = :x, asi que estas filas no cambian la reversion ni la rectificacion, y
-- llevan charge_spent = 0, asi que la conciliacion de cargas tampoco cambia.
-- El UNIQUE funcional suma COALESCE(challenge_id, ''): sin eso, con challenge_id NULL un item
-- podria tener dos ACQUIRED. Las filas con desafio conservan su unicidad anterior.
-- idx_inventory_item_transitions_account_created es para paginar el historial.
--
-- Backfill: un ACQUIRED por cada item existente, con su created_datetime. Las revocaciones
-- viejas no se cargan: no hay fecha exacta (solo la de la ultima modificacion del item).
-- =============================================================================
ALTER TABLE inventory_item_transitions
    DROP CHECK chk_inventory_item_transitions_statuses;

ALTER TABLE inventory_item_transitions
    DROP CHECK chk_inventory_item_transitions_charge;

ALTER TABLE inventory_item_transitions
    MODIFY COLUMN challenge_id CHAR(36) NULL,
    MODIFY COLUMN transition_type
        ENUM('RESERVED','RELEASED','RESOLVED','CHARGE_RESTORED','RECTIFICATION_SPENT','RECTIFICATION_RESTORED',
             'ACQUIRED','REVOKED') NOT NULL,
    MODIFY COLUMN from_status ENUM('AVAILABLE','EQUIPPED','RESERVED','CONSUMED','REVOKED') NULL,
    MODIFY COLUMN to_status ENUM('AVAILABLE','EQUIPPED','RESERVED','CONSUMED','REVOKED') NOT NULL;

ALTER TABLE inventory_item_transitions
    DROP INDEX uq_inventory_item_transitions_item_challenge_type,
    ADD UNIQUE KEY uq_inventory_item_transitions_item_challenge_type
        (item_id, (COALESCE(challenge_id, '')), transition_type, (COALESCE(result_revision, 0))),
    ADD KEY idx_inventory_item_transitions_account_created (account_id, created_datetime);

ALTER TABLE inventory_item_transitions
    ADD CONSTRAINT chk_inventory_item_transitions_statuses CHECK (
        (transition_type = 'RESERVED' AND from_status = 'EQUIPPED' AND to_status = 'RESERVED')
        OR (transition_type = 'RELEASED' AND from_status = 'RESERVED' AND to_status = 'AVAILABLE')
        OR (transition_type = 'RESOLVED' AND from_status = 'RESERVED'
            AND to_status IN ('AVAILABLE','CONSUMED'))
        OR (transition_type IN ('CHARGE_RESTORED', 'RECTIFICATION_RESTORED')
            AND (from_status = to_status OR (from_status = 'CONSUMED' AND to_status = 'AVAILABLE')))
        OR (transition_type = 'RECTIFICATION_SPENT' AND from_status IN ('AVAILABLE','EQUIPPED')
            AND to_status IN (from_status, 'CONSUMED'))
        OR (transition_type = 'ACQUIRED' AND from_status IS NULL AND to_status = 'AVAILABLE')
        OR (transition_type = 'REVOKED' AND from_status IN ('AVAILABLE','EQUIPPED') AND to_status = 'REVOKED')
    ),
    ADD CONSTRAINT chk_inventory_item_transitions_charge CHECK (
        (charge_spent = 0 OR transition_type IN ('RESOLVED', 'RECTIFICATION_SPENT'))
        AND (transition_type <> 'RECTIFICATION_SPENT' OR charge_spent = 1)
        AND (to_status <> 'CONSUMED' OR (charge_spent = 1 AND remaining_uses_after = 0))
        AND (charge_spent = 0 OR to_status = 'CONSUMED' OR remaining_uses_after > 0)
    ),
    ADD CONSTRAINT chk_inventory_item_transitions_challenge CHECK (
        (transition_type IN ('ACQUIRED', 'REVOKED')) = (challenge_id IS NULL)
    );

ALTER TABLE inventory_item_transitions_audit
    MODIFY COLUMN challenge_id CHAR(36) NULL,
    MODIFY COLUMN transition_type
        ENUM('RESERVED','RELEASED','RESOLVED','CHARGE_RESTORED','RECTIFICATION_SPENT','RECTIFICATION_RESTORED',
             'ACQUIRED','REVOKED') NOT NULL,
    MODIFY COLUMN from_status ENUM('AVAILABLE','EQUIPPED','RESERVED','CONSUMED','REVOKED') NULL,
    MODIFY COLUMN to_status ENUM('AVAILABLE','EQUIPPED','RESERVED','CONSUMED','REVOKED') NOT NULL;

-- El trigger de INSERT copia las mismas columnas: no se recrea.
INSERT INTO inventory_item_transitions
    (id, account_id, item_id, challenge_id, transition_type, from_status, to_status, charge_spent,
     remaining_uses_after, result_revision, created_datetime, created_user, last_updated_datetime,
     last_updated_user, is_active)
SELECT UUID(), i.account_id, i.id, NULL, 'ACQUIRED', NULL, 'AVAILABLE', 0,
       i.max_charges, NULL, i.created_datetime, '00000000-0000-0000-0000-000000000000', i.created_datetime,
       '00000000-0000-0000-0000-000000000000', 1
FROM inventory_items i;
