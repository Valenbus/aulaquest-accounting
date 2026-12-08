-- =============================================================================
-- Motivos de liberacion nuevos de coin_holds (tpi-accounting#308 y el retiro de pujas).
-- Version = timestamp real de creacion (skill migraciones-flyway). No edita V5 ni V9,
-- que ya estan mergeadas: las completa.
-- No toca datos ni tablas de otros modulos.
--
-- AUCTION_BID_WITHDRAWN: el postor retira su oferta y no puede volver a ofertar en esa
-- subasta (Mercado, tpi-market#200, 2026-10-18). El hold queda RELEASED como cualquier
-- otro: un create posterior de la misma orden responde HOLD_ALREADY_EXISTS.
-- COLLECTIVE_GOAL_NOT_REACHED, COLLECTIVE_CANCELLED y COLLECTIVE_LATE_CONTRIBUTION: las
-- tres liberaciones de un aporte a una meta colectiva, con los nombres confirmados por
-- los dos lados en tpi-market#200.
--
-- La tabla espejo coin_holds_audit lleva el mismo ENUM: si no, el trigger falla al
-- copiar una fila con el valor nuevo y se revierte la liberacion. Los triggers no se
-- recrean: copian la columna por nombre.
--
-- Los valores nuevos van al final del ENUM, asi MySQL no reescribe las filas existentes.
-- chk_coin_holds_release_reason no cambia: solo exige que haya motivo si y solo si el
-- hold esta RELEASED.
-- =============================================================================
ALTER TABLE coin_holds
    MODIFY release_reason ENUM('AUCTION_LOST','AUCTION_CANCELLED','PURCHASE_NOT_COMPLETED','TTL_EXPIRED',
        'ACCOUNT_DEACTIVATED','AUCTION_BID_WITHDRAWN','COLLECTIVE_GOAL_NOT_REACHED','COLLECTIVE_CANCELLED',
        'COLLECTIVE_LATE_CONTRIBUTION') NULL;

ALTER TABLE coin_holds_audit
    MODIFY release_reason ENUM('AUCTION_LOST','AUCTION_CANCELLED','PURCHASE_NOT_COMPLETED','TTL_EXPIRED',
        'ACCOUNT_DEACTIVATED','AUCTION_BID_WITHDRAWN','COLLECTIVE_GOAL_NOT_REACHED','COLLECTIVE_CANCELLED',
        'COLLECTIVE_LATE_CONTRIBUTION') NULL;
