-- =============================================================================
-- Tipo de orden COLLECTIVE_PURCHASE en coin_holds (meta colectiva, G12-HU101).
-- Version = timestamp real de creacion (skill migraciones-flyway). No edita V5 ni
-- V9, que ya estan mergeadas: las completa.
-- No toca datos ni tablas de otros modulos.
--
-- Cada aportante a una meta colectiva tiene su propio hold, con el mismo order_id
-- (el de la meta). UNIQUE(account_id, order_id) es por cuenta, asi que no cambia.
--
-- La tabla espejo coin_holds_audit lleva el mismo ENUM: si no, el trigger de V10
-- falla al copiar una fila con el valor nuevo. Los triggers no se recrean: copian
-- la columna por nombre.
--
-- Agregar un valor al final del ENUM no reescribe las filas existentes.
-- =============================================================================
ALTER TABLE coin_holds
    MODIFY order_type ENUM('DIRECT_PURCHASE','AUCTION_BID','COLLECTIVE_PURCHASE') NOT NULL;

ALTER TABLE coin_holds_audit
    MODIFY order_type ENUM('DIRECT_PURCHASE','AUCTION_BID','COLLECTIVE_PURCHASE') NOT NULL;
