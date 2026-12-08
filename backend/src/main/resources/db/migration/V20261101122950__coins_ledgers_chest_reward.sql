-- =============================================================================
-- Recompensa del minijuego del cofre en coins_ledgers (issue #417).
-- Version = timestamp real de creacion (skill migraciones-flyway). Completa las migraciones
-- anteriores del ENUM sin editarlas; el valor nuevo va al final, asi MySQL no reescribe filas.
-- La tabla espejo lleva el mismo ENUM: si no, el trigger de V10 falla y se revierte el asiento.
--
-- Un intento acredita una sola vez en toda la base, no por cuenta: asi el mismo attempt_id
-- con otro alumno se detecta como reutilizacion. Para otro movement_type la expresion da
-- NULL y los NULL no colisionan en un UNIQUE, igual que uq_coins_ledgers_challenge_credit.
-- =============================================================================
ALTER TABLE coins_ledgers
    MODIFY movement_type ENUM('CHALLENGE_CREDIT','DIRECT_PURCHASE_DEBIT','AUCTION_WIN_DEBIT','COINS_REVERSAL','COLLECTIVE_PURCHASE_DEBIT','COLLECTIVE_FORFEIT_DEBIT','CHALLENGE_ADJUSTMENT_CREDIT','CHALLENGE_ADJUSTMENT_DEBIT','CHEST_REWARD_CREDIT') NOT NULL;

ALTER TABLE coins_ledgers_audit
    MODIFY movement_type ENUM('CHALLENGE_CREDIT','DIRECT_PURCHASE_DEBIT','AUCTION_WIN_DEBIT','COINS_REVERSAL','COLLECTIVE_PURCHASE_DEBIT','COLLECTIVE_FORFEIT_DEBIT','CHALLENGE_ADJUSTMENT_CREDIT','CHALLENGE_ADJUSTMENT_DEBIT','CHEST_REWARD_CREDIT') NOT NULL;

ALTER TABLE coins_ledgers
    ADD UNIQUE KEY uq_coins_ledgers_chest_reward
        ((CASE WHEN movement_type = 'CHEST_REWARD_CREDIT' THEN source_reference_id END));
