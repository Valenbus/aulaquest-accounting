-- =============================================================================
-- REVOKED: quinto estado de un item de inventario, terminal.
-- Mercado acredita el item antes de confirmar el cobro; si la compra no se completa
-- pide la revocacion (ITEM_REVOKE_REQUESTED) y el item deja de ser del alumno.
-- Un item AVAILABLE o EQUIPPED pasa a REVOKED; uno RESERVED o CONSUMED no se revoca.
-- Los CHECK de inventory_items no cambian: REVOKED lleva reserved_challenge_id y
-- consumed_challenge_id en NULL, como cualquier estado que no es RESERVED ni CONSUMED.
-- =============================================================================
ALTER TABLE inventory_items
    MODIFY COLUMN status ENUM('AVAILABLE','EQUIPPED','RESERVED','CONSUMED','REVOKED')
        NOT NULL DEFAULT 'AVAILABLE';

ALTER TABLE inventory_items_audit
    MODIFY COLUMN status ENUM('AVAILABLE','EQUIPPED','RESERVED','CONSUMED','REVOKED') NOT NULL;

-- =============================================================================
-- REVOKED_ORDERS
-- Ordenes de Mercado cuya revocacion Accounting ya atendio sin encontrar el item. Si el
-- ITEM_CONFIRMED de esa orden llega despues, no se acredita y se responde
-- ITEM_CREDIT_FAILED con ORDER_REVOKED. Una fila por cuenta y orden.
--
-- Append-only: la aplicacion solo inserta (INSERT ... ON DUPLICATE KEY UPDATE id = id) y
-- nunca actualiza ni borra, asi que lleva solo el trigger de INSERT y figura en
-- INSERT_ONLY_TABLES de SchemaConformanceTest.
-- Sin indice propio para la FK: uq_revoked_orders_account_order empieza por account_id.
-- =============================================================================
CREATE TABLE revoked_orders (
    id                    CHAR(36)        NOT NULL,
    account_id            CHAR(36)        NOT NULL,
    order_id              CHAR(36)        NOT NULL,
    revoke_reason         VARCHAR(64)     NOT NULL,
    event_id              CHAR(36)        NOT NULL,
    created_datetime      DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_user          CHAR(36)        NOT NULL,
    last_updated_datetime DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    last_updated_user     CHAR(36)        NOT NULL,
    is_active             TINYINT(1)      NOT NULL DEFAULT 1,
    PRIMARY KEY (id),
    UNIQUE KEY uq_revoked_orders_account_order (account_id, order_id),
    CONSTRAINT fk_revoked_orders_account
        FOREIGN KEY (account_id) REFERENCES student_accounts (id)
        ON UPDATE RESTRICT ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE revoked_orders_audit (
    version               BIGINT AUTO_INCREMENT PRIMARY KEY,
    id                    CHAR(36)        NOT NULL,
    account_id            CHAR(36)        NOT NULL,
    order_id              CHAR(36)        NOT NULL,
    revoke_reason         VARCHAR(64)     NOT NULL,
    event_id              CHAR(36)        NOT NULL,
    created_datetime      DATETIME(6)     NOT NULL,
    created_user          CHAR(36)        NOT NULL,
    last_updated_datetime DATETIME(6)     NOT NULL,
    last_updated_user     CHAR(36)        NOT NULL,
    is_active             TINYINT(1)      NOT NULL,
    KEY idx_revoked_orders_audit_id (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

DELIMITER $$

CREATE TRIGGER trg_revoked_orders_ai AFTER INSERT ON revoked_orders
FOR EACH ROW
BEGIN
    INSERT INTO revoked_orders_audit
        (id, account_id, order_id, revoke_reason, event_id, created_datetime, created_user,
         last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.order_id, NEW.revoke_reason, NEW.event_id, NEW.created_datetime,
         NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

DELIMITER ;
