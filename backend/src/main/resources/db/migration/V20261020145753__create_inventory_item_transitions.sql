-- =============================================================================
-- INVENTORY_ITEM_TRANSITIONS
-- Registro de las transiciones de un item de inventario que ocurren POR UN DESAFIO:
-- reservar (RESERVED), liberar sin gastar carga (RELEASED) y resolver (RESOLVED, con o
-- sin carga gastada). Es el prerrequisito para poder revertir "las cargas que gasto el
-- intento X": inventory_items solo guarda el ultimo intento y solo al llegar a CONSUMED.
-- challenge_id es el id_attempt de Motor, como en challenge_settlements.
-- Equipar, desequipar, acreditar y revocar NO se registran.
--
-- Se escribe en la misma transaccion de la transicion, con la cuenta y el item ya
-- bloqueados. Un item se reserva, libera o resuelve una sola vez por intento: el UNIQUE
-- lo garantiza y hace idempotente un reintento.
--
-- Append-only: la aplicacion solo inserta (INSERT ... ON DUPLICATE KEY UPDATE id = id,
-- que ante un duplicado no cambia nada) y nunca actualiza ni borra. Por eso lleva solo
-- el trigger de INSERT, como challenge_settlements, y figura en INSERT_ONLY_TABLES de
-- SchemaConformanceTest.
--
-- Sin indice propio para las FK: el UNIQUE empieza por item_id e
-- idx_inventory_item_transitions_account_challenge empieza por account_id.
-- Sin backfill: no hay datos que migrar.
-- =============================================================================
CREATE TABLE inventory_item_transitions (
    id                    CHAR(36)        NOT NULL,
    account_id            CHAR(36)        NOT NULL,
    item_id               CHAR(36)        NOT NULL,
    challenge_id          CHAR(36)        NOT NULL,
    transition_type       ENUM('RESERVED','RELEASED','RESOLVED') NOT NULL,
    from_status           ENUM('AVAILABLE','EQUIPPED','RESERVED','CONSUMED') NOT NULL,
    to_status             ENUM('AVAILABLE','EQUIPPED','RESERVED','CONSUMED') NOT NULL,
    charge_spent          TINYINT(1)      NOT NULL DEFAULT 0,
    remaining_uses_after  INT             NOT NULL,
    created_datetime      DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_user          CHAR(36)        NOT NULL,
    last_updated_datetime DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    last_updated_user     CHAR(36)        NOT NULL,
    is_active             TINYINT(1)      NOT NULL DEFAULT 1,
    PRIMARY KEY (id),
    UNIQUE KEY uq_inventory_item_transitions_item_challenge_type (item_id, challenge_id, transition_type),
    KEY idx_inventory_item_transitions_account_challenge (account_id, challenge_id),
    CONSTRAINT fk_inventory_item_transitions_account
        FOREIGN KEY (account_id) REFERENCES student_accounts (id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT fk_inventory_item_transitions_item
        FOREIGN KEY (item_id) REFERENCES inventory_items (id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    -- Cada tipo de transicion sale de un estado y llega a otros fijos. REVOKED no aparece:
    -- la revocacion no pasa por un desafio.
    CONSTRAINT chk_inventory_item_transitions_statuses CHECK (
        (transition_type = 'RESERVED' AND from_status = 'EQUIPPED' AND to_status = 'RESERVED')
        OR (transition_type = 'RELEASED' AND from_status = 'RESERVED' AND to_status = 'AVAILABLE')
        OR (transition_type = 'RESOLVED' AND from_status = 'RESERVED'
            AND to_status IN ('AVAILABLE','CONSUMED'))
    ),
    -- Solo una resolucion gasta una carga. Un item llega a CONSUMED solo gastando la ultima, y si gasta una
    -- y sigue disponible es porque le quedan cargas.
    CONSTRAINT chk_inventory_item_transitions_charge CHECK (
        (charge_spent = 0 OR transition_type = 'RESOLVED')
        AND (to_status <> 'CONSUMED' OR (charge_spent = 1 AND remaining_uses_after = 0))
        AND (charge_spent = 0 OR to_status = 'CONSUMED' OR remaining_uses_after > 0)
    ),
    CONSTRAINT chk_inventory_item_transitions_remaining CHECK (remaining_uses_after >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE inventory_item_transitions_audit (
    version               BIGINT AUTO_INCREMENT PRIMARY KEY,
    id                    CHAR(36)        NOT NULL,
    account_id            CHAR(36)        NOT NULL,
    item_id               CHAR(36)        NOT NULL,
    challenge_id          CHAR(36)        NOT NULL,
    transition_type       ENUM('RESERVED','RELEASED','RESOLVED') NOT NULL,
    from_status           ENUM('AVAILABLE','EQUIPPED','RESERVED','CONSUMED') NOT NULL,
    to_status             ENUM('AVAILABLE','EQUIPPED','RESERVED','CONSUMED') NOT NULL,
    charge_spent          TINYINT(1)      NOT NULL,
    remaining_uses_after  INT             NOT NULL,
    created_datetime      DATETIME(6)     NOT NULL,
    created_user          CHAR(36)        NOT NULL,
    last_updated_datetime DATETIME(6)     NOT NULL,
    last_updated_user     CHAR(36)        NOT NULL,
    is_active             TINYINT(1)      NOT NULL,
    KEY idx_inventory_item_transitions_audit_id (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

DELIMITER $$

CREATE TRIGGER trg_inventory_item_transitions_ai AFTER INSERT ON inventory_item_transitions
FOR EACH ROW
BEGIN
    INSERT INTO inventory_item_transitions_audit
        (id, account_id, item_id, challenge_id, transition_type, from_status, to_status, charge_spent,
         remaining_uses_after, created_datetime, created_user, last_updated_datetime, last_updated_user,
         is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.item_id, NEW.challenge_id, NEW.transition_type, NEW.from_status,
         NEW.to_status, NEW.charge_spent, NEW.remaining_uses_after, NEW.created_datetime, NEW.created_user,
         NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

DELIMITER ;
