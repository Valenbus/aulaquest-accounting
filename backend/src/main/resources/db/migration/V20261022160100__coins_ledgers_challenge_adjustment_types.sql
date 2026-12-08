-- =============================================================================
-- Tipos de ajuste por rectificacion de nota en coins_ledgers (CHALLENGE_RESULT_RECTIFIED).
-- Version = timestamp real de creacion (skill migraciones-flyway). No edita V2 ni V9 ni
-- V20261018143844, que ya estan mergeadas: las completa.
--
-- CHALLENGE_ADJUSTMENT_CREDIT: un profesor rectifico la nota y el intento vale mas
-- monedas que las ya acreditadas (monto positivo).
-- CHALLENGE_ADJUSTMENT_DEBIT: vale menos (monto negativo).
-- Son dos tipos y no uno con signo variable, como los dos debitos colectivos: cada
-- tipo tiene un signo fijo y resuelve a un solo evento (BALANCE_CREDITED o
-- BALANCE_DEBITED). Ninguno es una reversion: reversion_of_id queda nulo, y
-- uq_coins_ledgers_challenge_credit sigue siendo solo de CHALLENGE_CREDIT.
--
-- La tabla espejo coins_ledgers_audit lleva el mismo ENUM: si no, el trigger de V10
-- falla al copiar una fila con el valor nuevo y se revierte el asiento. Los triggers
-- no se recrean. Los valores nuevos van al final del ENUM, asi MySQL no reescribe las
-- filas existentes. chk_coins_ledgers_reversal_actor no cambia: exige actor nulo para
-- todo movimiento que no sea COINS_REVERSAL.
-- =============================================================================
ALTER TABLE coins_ledgers
    MODIFY movement_type ENUM('CHALLENGE_CREDIT','DIRECT_PURCHASE_DEBIT','AUCTION_WIN_DEBIT','COINS_REVERSAL','COLLECTIVE_PURCHASE_DEBIT','COLLECTIVE_FORFEIT_DEBIT','CHALLENGE_ADJUSTMENT_CREDIT','CHALLENGE_ADJUSTMENT_DEBIT') NOT NULL;

ALTER TABLE coins_ledgers_audit
    MODIFY movement_type ENUM('CHALLENGE_CREDIT','DIRECT_PURCHASE_DEBIT','AUCTION_WIN_DEBIT','COINS_REVERSAL','COLLECTIVE_PURCHASE_DEBIT','COLLECTIVE_FORFEIT_DEBIT','CHALLENGE_ADJUSTMENT_CREDIT','CHALLENGE_ADJUSTMENT_DEBIT') NOT NULL;
