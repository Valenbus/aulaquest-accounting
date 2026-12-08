-- =============================================================================
-- Premio en monedas de un cofre comprado en la tienda de Mercado (issue #419).
-- Mercado lo pide con CHEST_REWARD_CREDIT en market.events, despues de que el
-- HOLD_CONFIRMED cobro el cofre. No es el CHEST_REWARD_CREDIT de coins_ledgers,
-- que es el premio del minijuego del cofre en el mapa (#417): por eso el tipo de
-- movimiento tiene otro nombre.
-- Version = timestamp real de creacion (skill migraciones-flyway). Completa las
-- migraciones anteriores del ENUM sin editarlas; el valor nuevo va al final, asi
-- MySQL no reescribe filas. La tabla espejo lleva el mismo ENUM: si no, el trigger
-- de V10 falla y se revierte el asiento.
--
-- No lleva actor (lo pide Mercado), asi que chk_coins_ledgers_performed_by_actor
-- no cambia. Un premio por cuenta y orden: source_reference_id es el order_id de la
-- orden del cofre, el mismo de su DIRECT_PURCHASE_DEBIT. Para otro movement_type
-- las dos expresiones dan NULL y no colisionan, igual que
-- uq_coins_ledgers_challenge_credit.
-- =============================================================================
ALTER TABLE coins_ledgers
    MODIFY movement_type ENUM('CHALLENGE_CREDIT','DIRECT_PURCHASE_DEBIT','AUCTION_WIN_DEBIT','COINS_REVERSAL','COLLECTIVE_PURCHASE_DEBIT','COLLECTIVE_FORFEIT_DEBIT','CHALLENGE_ADJUSTMENT_CREDIT','CHALLENGE_ADJUSTMENT_DEBIT','CHEST_REWARD_CREDIT','MANUAL_GRANT_CREDIT','MANUAL_GRANT_DEBIT','AUCTION_LOSING_BID_DEBIT','CHEST_COIN_PRIZE_CREDIT') NOT NULL;

ALTER TABLE coins_ledgers_audit
    MODIFY movement_type ENUM('CHALLENGE_CREDIT','DIRECT_PURCHASE_DEBIT','AUCTION_WIN_DEBIT','COINS_REVERSAL','COLLECTIVE_PURCHASE_DEBIT','COLLECTIVE_FORFEIT_DEBIT','CHALLENGE_ADJUSTMENT_CREDIT','CHALLENGE_ADJUSTMENT_DEBIT','CHEST_REWARD_CREDIT','MANUAL_GRANT_CREDIT','MANUAL_GRANT_DEBIT','AUCTION_LOSING_BID_DEBIT','CHEST_COIN_PRIZE_CREDIT') NOT NULL;

ALTER TABLE coins_ledgers
    ADD UNIQUE KEY uq_coins_ledgers_chest_coin_prize
        ((CASE WHEN movement_type = 'CHEST_COIN_PRIZE_CREDIT' THEN account_id END),
         (CASE WHEN movement_type = 'CHEST_COIN_PRIZE_CREDIT' THEN source_reference_id END));
