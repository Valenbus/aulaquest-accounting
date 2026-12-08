-- =============================================================================
-- Motivo de liberacion nuevo de coin_holds (PURCHASE_REJECTED).
-- Version = timestamp real de creacion (skill migraciones-flyway). No edita V5, V9
-- ni V20261019041616, que ya estan mergeadas: las completa.
-- No toca datos ni tablas de otros modulos.
--
-- PURCHASE_REJECTED: una compra directa de Creditos de IA (DIRECT_PURCHASE con offer_id)
-- que se rechaza por saldo insuficiente se registra con el hold ya RELEASED, sin tocar
-- saldos, para que la consulta por orden de LLM (GET /api/accounting/holds?course_id&student_id&order_id)
-- confirme que nada quedo retenido y LLM pueda devolver los creditos reservados.
--
-- La tabla espejo coin_holds_audit lleva el mismo ENUM: si no, el trigger falla al
-- copiar una fila con el valor nuevo y se revierte la operacion. Los triggers no se
-- recrean: copian la columna por nombre.
--
-- El valor nuevo va al final del ENUM, asi MySQL no reescribe las filas existentes.
-- chk_coin_holds_release_reason no cambia: solo exige que haya motivo si y solo si el
-- hold esta RELEASED.
-- =============================================================================
ALTER TABLE coin_holds
    MODIFY release_reason ENUM('AUCTION_LOST','AUCTION_CANCELLED','PURCHASE_NOT_COMPLETED','TTL_EXPIRED',
        'ACCOUNT_DEACTIVATED','AUCTION_BID_WITHDRAWN','COLLECTIVE_GOAL_NOT_REACHED','COLLECTIVE_CANCELLED',
        'COLLECTIVE_LATE_CONTRIBUTION','PURCHASE_REJECTED') NULL;

ALTER TABLE coin_holds_audit
    MODIFY release_reason ENUM('AUCTION_LOST','AUCTION_CANCELLED','PURCHASE_NOT_COMPLETED','TTL_EXPIRED',
        'ACCOUNT_DEACTIVATED','AUCTION_BID_WITHDRAWN','COLLECTIVE_GOAL_NOT_REACHED','COLLECTIVE_CANCELLED',
        'COLLECTIVE_LATE_CONTRIBUTION','PURCHASE_REJECTED') NULL;
