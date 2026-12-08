-- =============================================================================
-- Casino de Mercado (issue #503): tipo de orden CASINO_BUY_IN en coin_holds y los
-- dos asientos del casino en coins_ledgers.
-- Version = timestamp real de creacion (skill migraciones-flyway). Completa las
-- migraciones anteriores de los ENUM sin editarlas; cada valor nuevo va al final,
-- asi MySQL no reescribe filas. Las tablas espejo llevan el mismo ENUM: si no, los
-- triggers de V10 (y sus recreaciones) fallan y se revierte el cambio de negocio.
-- Los triggers no se recrean: copian la columna por nombre.
--
-- CASINO_BUY_IN: la entrada del alumno a una sala. Se confirma de a uno, como una
-- compra directa, y su asiento es CASINO_BUY_IN_DEBIT (monto negativo).
-- CASINO_PAYOUT_CREDIT: las fichas que le quedaron al retirarse. Ninguno lleva
-- actor (los pide Mercado), asi que chk_coins_ledgers_performed_by_actor no cambia.
-- Un retiro por cuenta y sesion: source_reference_id es el session_id de Mercado.
-- Para otro movement_type las dos expresiones dan NULL y no colisionan, igual que
-- uq_coins_ledgers_chest_coin_prize.
-- =============================================================================
ALTER TABLE coin_holds
    MODIFY order_type ENUM('DIRECT_PURCHASE','AUCTION_BID','COLLECTIVE_PURCHASE','CASINO_BUY_IN') NOT NULL;

ALTER TABLE coin_holds_audit
    MODIFY order_type ENUM('DIRECT_PURCHASE','AUCTION_BID','COLLECTIVE_PURCHASE','CASINO_BUY_IN') NOT NULL;

ALTER TABLE coins_ledgers
    MODIFY movement_type ENUM('CHALLENGE_CREDIT','DIRECT_PURCHASE_DEBIT','AUCTION_WIN_DEBIT','COINS_REVERSAL','COLLECTIVE_PURCHASE_DEBIT','COLLECTIVE_FORFEIT_DEBIT','CHALLENGE_ADJUSTMENT_CREDIT','CHALLENGE_ADJUSTMENT_DEBIT','CHEST_REWARD_CREDIT','MANUAL_GRANT_CREDIT','MANUAL_GRANT_DEBIT','AUCTION_LOSING_BID_DEBIT','CHEST_COIN_PRIZE_CREDIT','CASINO_BUY_IN_DEBIT','CASINO_PAYOUT_CREDIT') NOT NULL;

ALTER TABLE coins_ledgers_audit
    MODIFY movement_type ENUM('CHALLENGE_CREDIT','DIRECT_PURCHASE_DEBIT','AUCTION_WIN_DEBIT','COINS_REVERSAL','COLLECTIVE_PURCHASE_DEBIT','COLLECTIVE_FORFEIT_DEBIT','CHALLENGE_ADJUSTMENT_CREDIT','CHALLENGE_ADJUSTMENT_DEBIT','CHEST_REWARD_CREDIT','MANUAL_GRANT_CREDIT','MANUAL_GRANT_DEBIT','AUCTION_LOSING_BID_DEBIT','CHEST_COIN_PRIZE_CREDIT','CASINO_BUY_IN_DEBIT','CASINO_PAYOUT_CREDIT') NOT NULL;

ALTER TABLE coins_ledgers
    ADD UNIQUE KEY uq_coins_ledgers_casino_payout
        ((CASE WHEN movement_type = 'CASINO_PAYOUT_CREDIT' THEN account_id END),
         (CASE WHEN movement_type = 'CASINO_PAYOUT_CREDIT' THEN source_reference_id END));
