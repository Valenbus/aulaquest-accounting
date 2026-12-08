-- =============================================================================
-- Bono de un desafio como asiento aparte (issue #585): CHALLENGE_BONUS_CREDIT.
-- Version = timestamp real de creacion (skill migraciones-flyway). Completa las
-- migraciones anteriores del ENUM sin editarlas; el valor nuevo va al final, asi
-- MySQL no reescribe filas. La tabla espejo lleva el mismo ENUM: si no, los
-- triggers de V10 (y sus recreaciones) fallan y se revierte el cambio de negocio.
-- Los triggers no se recrean: copian la columna por nombre.
--
-- Un intento aprobado con bonos se acredita en dos asientos con el mismo
-- source_reference_id: CHALLENGE_CREDIT por coins menos los bonos y
-- CHALLENGE_BONUS_CREDIT por la suma de los bonos. Si los bonos son todo el monto,
-- solo queda el del bono. Un bono por cuenta e intento: para otro movement_type las
-- dos expresiones dan NULL y no colisionan, igual que uq_coins_ledgers_challenge_credit.
--
-- chk_coins_ledgers_amount_sign (V20261117184244) lista los tipos positivos: el nuevo
-- se suma ahi. Se borra y se vuelve a crear en dos sentencias para no depender de que
-- MySQL acepte DROP y ADD del mismo CHECK en una sola. Agregar un CHECK reconstruye
-- coins_ledgers y frena las escrituras de monedas mientras dura: ver "Cuando desplegar"
-- en docs/runbooks/ledgers-precheck-inmutabilidad.md. La tabla se reconstruye dos veces
-- (el indice funcional y el CHECK). Si la migracion falla entre las dos sentencias,
-- coins_ledgers queda sin chk_coins_ledgers_amount_sign hasta recuperarla: ver
-- docs/runbooks/migracion-fallida.md.
-- =============================================================================
ALTER TABLE coins_ledgers
    MODIFY movement_type ENUM('CHALLENGE_CREDIT','DIRECT_PURCHASE_DEBIT','AUCTION_WIN_DEBIT','COINS_REVERSAL','COLLECTIVE_PURCHASE_DEBIT','COLLECTIVE_FORFEIT_DEBIT','CHALLENGE_ADJUSTMENT_CREDIT','CHALLENGE_ADJUSTMENT_DEBIT','CHEST_REWARD_CREDIT','MANUAL_GRANT_CREDIT','MANUAL_GRANT_DEBIT','AUCTION_LOSING_BID_DEBIT','CHEST_COIN_PRIZE_CREDIT','CASINO_BUY_IN_DEBIT','CASINO_PAYOUT_CREDIT','CHALLENGE_BONUS_CREDIT') NOT NULL,
    DROP CHECK chk_coins_ledgers_amount_sign,
    ADD UNIQUE KEY uq_coins_ledgers_challenge_bonus
        ((CASE WHEN movement_type = 'CHALLENGE_BONUS_CREDIT' THEN account_id END),
         (CASE WHEN movement_type = 'CHALLENGE_BONUS_CREDIT' THEN source_reference_id END));

ALTER TABLE coins_ledgers
    ADD CONSTRAINT chk_coins_ledgers_amount_sign CHECK (
        (movement_type IN ('CHALLENGE_CREDIT', 'CHALLENGE_BONUS_CREDIT', 'CHALLENGE_ADJUSTMENT_CREDIT',
                           'CHEST_REWARD_CREDIT', 'CHEST_COIN_PRIZE_CREDIT', 'MANUAL_GRANT_CREDIT',
                           'CASINO_PAYOUT_CREDIT')
            AND amount > 0)
        OR (movement_type IN ('DIRECT_PURCHASE_DEBIT', 'AUCTION_WIN_DEBIT', 'AUCTION_LOSING_BID_DEBIT',
                              'COLLECTIVE_PURCHASE_DEBIT', 'COLLECTIVE_FORFEIT_DEBIT',
                              'CHALLENGE_ADJUSTMENT_DEBIT', 'MANUAL_GRANT_DEBIT', 'CASINO_BUY_IN_DEBIT')
            AND amount < 0)
        OR (movement_type = 'COINS_REVERSAL' AND amount <> 0)
    );

ALTER TABLE coins_ledgers_audit
    MODIFY movement_type ENUM('CHALLENGE_CREDIT','DIRECT_PURCHASE_DEBIT','AUCTION_WIN_DEBIT','COINS_REVERSAL','COLLECTIVE_PURCHASE_DEBIT','COLLECTIVE_FORFEIT_DEBIT','CHALLENGE_ADJUSTMENT_CREDIT','CHALLENGE_ADJUSTMENT_DEBIT','CHEST_REWARD_CREDIT','MANUAL_GRANT_CREDIT','MANUAL_GRANT_DEBIT','AUCTION_LOSING_BID_DEBIT','CHEST_COIN_PRIZE_CREDIT','CASINO_BUY_IN_DEBIT','CASINO_PAYOUT_CREDIT','CHALLENGE_BONUS_CREDIT') NOT NULL;
