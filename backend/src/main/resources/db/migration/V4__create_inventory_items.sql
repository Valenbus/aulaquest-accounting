-- =============================================================================
-- INVENTORY_ITEMS
-- =============================================================================
CREATE TABLE inventory_items (
    id                      CHAR(36)        NOT NULL,
    account_id              CHAR(36)        NOT NULL,
    catalog_item_id         CHAR(36)        NOT NULL,   -- id del ítem en el catálogo de Mercado (externo, sin FK cross-service)
    item_name               VARCHAR(50)     NOT NULL,
    item_type                VARCHAR(50)    NOT NULL,   -- SHIELD, BOOST_XP, BOOST_COINS, LIFE, STREAK_FREEZE, LOOT_CHEST, ...
    item_effect              VARCHAR(50)    NOT NULL,
    -- Alcance de desafíos en los que protege/aplica. Hoy solo lo puebla SHIELD,
    -- pero se deja abierto a cualquier item_type: queda NULL para los tipos que
    -- no lo necesiten, sin CHECK que lo restrinja a uno en particular.
    applicable_challenge_scope ENUM('NO_EXAMS','ALL','PRACTICAL_ONLY','THEORETICAL_ONLY') NULL,
    order_id                CHAR(36)        NOT NULL,   -- compra a Mercado que originó la instancia
    status                   ENUM('AVAILABLE','EQUIPPED','RESERVED','CONSUMED') NOT NULL DEFAULT 'AVAILABLE',
    max_charges              INT            NOT NULL,   -- techo con el que nació la instancia al comprarla
    remaining_uses          INT             NOT NULL,   -- entra en max_charges al comprar, decrece hasta 0
    reserved_challenge_id   CHAR(36)        NULL,       -- poblado solo si status = RESERVED
    consumed_challenge_id   CHAR(36)        NULL,       -- poblado solo si status = CONSUMED (terminal)
    consumed_datetime       DATETIME(6)     NULL,
    created_datetime        DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_user            CHAR(36)        NOT NULL,
    last_updated_datetime   DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    last_updated_user       CHAR(36)        NOT NULL,
    is_active                TINYINT(1)     NOT NULL DEFAULT 1,
    PRIMARY KEY (id),
    KEY idx_inventory_items_account (account_id),
    KEY idx_inventory_items_catalog_item (catalog_item_id),
    KEY idx_inventory_items_order (order_id),
    KEY idx_inventory_items_status (status),
    CONSTRAINT fk_inventory_items_account
        FOREIGN KEY (account_id) REFERENCES student_accounts (id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT chk_inventory_items_max_charges_positive CHECK (max_charges > 0),
    CONSTRAINT chk_inventory_items_remaining_uses_range CHECK (remaining_uses >= 0 AND remaining_uses <= max_charges),
    CONSTRAINT chk_inventory_items_reserved CHECK (
        (status = 'RESERVED' AND reserved_challenge_id IS NOT NULL)
        OR (status <> 'RESERVED' AND reserved_challenge_id IS NULL)
    ),
    CONSTRAINT chk_inventory_items_consumed CHECK (
        (status = 'CONSUMED' AND consumed_challenge_id IS NOT NULL AND remaining_uses = 0)
        OR (status <> 'CONSUMED' AND consumed_challenge_id IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- INVARIANTE de aplicación: CONSUMED es terminal (ninguna fila que llegue ahí
-- vuelve a cambiar de estado), CONSUMED solo se alcanza desde RESERVED cuando
-- remaining_uses llega a 0, y el decremento de remaining_uses + el cambio de
-- estado deben ser atómicos (misma transacción) -- estas reglas de transición
-- no las puede garantizar el DDL, van en el código de servicio.
