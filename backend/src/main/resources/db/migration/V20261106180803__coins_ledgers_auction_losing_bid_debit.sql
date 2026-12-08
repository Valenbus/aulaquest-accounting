-- =============================================================================
-- Debito de una oferta perdedora en una subasta donde las ofertas perdedoras pagan
-- (losing_bids_pay de Mercado, issue #453).
-- Version = timestamp real de creacion (skill migraciones-flyway). Completa las
-- migraciones anteriores del ENUM sin editarlas; el valor nuevo va al final, asi MySQL
-- no reescribe filas. La tabla espejo lleva el mismo ENUM: si no, el trigger de V10
-- falla y se revierte el asiento.
--
-- No lleva actor (lo pide Mercado al confirmar el hold), asi que el CHECK
-- chk_coins_ledgers_performed_by_actor no cambia.
-- =============================================================================
ALTER TABLE coins_ledgers
    MODIFY movement_type ENUM('CHALLENGE_CREDIT','DIRECT_PURCHASE_DEBIT','AUCTION_WIN_DEBIT','COINS_REVERSAL','COLLECTIVE_PURCHASE_DEBIT','COLLECTIVE_FORFEIT_DEBIT','CHALLENGE_ADJUSTMENT_CREDIT','CHALLENGE_ADJUSTMENT_DEBIT','CHEST_REWARD_CREDIT','MANUAL_GRANT_CREDIT','MANUAL_GRANT_DEBIT','AUCTION_LOSING_BID_DEBIT') NOT NULL;

ALTER TABLE coins_ledgers_audit
    MODIFY movement_type ENUM('CHALLENGE_CREDIT','DIRECT_PURCHASE_DEBIT','AUCTION_WIN_DEBIT','COINS_REVERSAL','COLLECTIVE_PURCHASE_DEBIT','COLLECTIVE_FORFEIT_DEBIT','CHALLENGE_ADJUSTMENT_CREDIT','CHALLENGE_ADJUSTMENT_DEBIT','CHEST_REWARD_CREDIT','MANUAL_GRANT_CREDIT','MANUAL_GRANT_DEBIT','AUCTION_LOSING_BID_DEBIT') NOT NULL;
