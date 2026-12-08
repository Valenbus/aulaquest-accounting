-- =============================================================================
-- TRIGGERS DE AUDITORÍA (AFTER INSERT / AFTER UPDATE -> INSERT en _audit)
-- coins_ledgers y lives_ledgers son append-only por diseño de dominio (ningún
-- UPDATE/DELETE debería llegar a la BD), por eso solo llevan trigger de INSERT;
-- el resto lleva INSERT + UPDATE.
-- =============================================================================

DELIMITER $$

-- ---- student_accounts ----
CREATE TRIGGER trg_student_accounts_ai AFTER INSERT ON student_accounts
FOR EACH ROW
BEGIN
    INSERT INTO student_accounts_audit
        (id, student_id, course_cohort_id, enrollment_id, total_balance, reserved_balance,
         current_lives, reserved_lives, total_lives_lost, deletion_reason, deleted_datetime,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.student_id, NEW.course_cohort_id, NEW.enrollment_id, NEW.total_balance, NEW.reserved_balance,
         NEW.current_lives, NEW.reserved_lives, NEW.total_lives_lost, NEW.deletion_reason, NEW.deleted_datetime,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

CREATE TRIGGER trg_student_accounts_au AFTER UPDATE ON student_accounts
FOR EACH ROW
BEGIN
    INSERT INTO student_accounts_audit
        (id, student_id, course_cohort_id, enrollment_id, total_balance, reserved_balance,
         current_lives, reserved_lives, total_lives_lost, deletion_reason, deleted_datetime,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.student_id, NEW.course_cohort_id, NEW.enrollment_id, NEW.total_balance, NEW.reserved_balance,
         NEW.current_lives, NEW.reserved_lives, NEW.total_lives_lost, NEW.deletion_reason, NEW.deleted_datetime,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

-- ---- coins_ledgers (append-only: solo INSERT) ----
CREATE TRIGGER trg_coins_ledgers_ai AFTER INSERT ON coins_ledgers
FOR EACH ROW
BEGIN
    INSERT INTO coins_ledgers_audit
        (id, account_id, amount, balance_after, movement_type, source_reference_id, reversion_of_id,
         performed_by_actor_id, performed_by_actor_role, description,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.amount, NEW.balance_after, NEW.movement_type, NEW.source_reference_id, NEW.reversion_of_id,
         NEW.performed_by_actor_id, NEW.performed_by_actor_role, NEW.description,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

-- ---- lives_ledgers (append-only: solo INSERT) ----
CREATE TRIGGER trg_lives_ledgers_ai AFTER INSERT ON lives_ledgers
FOR EACH ROW
BEGIN
    INSERT INTO lives_ledgers_audit
        (id, account_id, quantity, lives_after, movement_type, source_reference_id, reversion_of_id,
         performed_by_actor_id, performed_by_actor_role, description,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.quantity, NEW.lives_after, NEW.movement_type, NEW.source_reference_id, NEW.reversion_of_id,
         NEW.performed_by_actor_id, NEW.performed_by_actor_role, NEW.description,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

-- ---- inventory_items ----
CREATE TRIGGER trg_inventory_items_ai AFTER INSERT ON inventory_items
FOR EACH ROW
BEGIN
    INSERT INTO inventory_items_audit
        (id, account_id, catalog_item_id, item_name, item_type, item_effect, applicable_challenge_scope,
         order_id, status, max_charges, remaining_uses,
         reserved_challenge_id, consumed_challenge_id, consumed_datetime,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.catalog_item_id, NEW.item_name, NEW.item_type, NEW.item_effect, NEW.applicable_challenge_scope,
         NEW.order_id, NEW.status, NEW.max_charges, NEW.remaining_uses,
         NEW.reserved_challenge_id, NEW.consumed_challenge_id, NEW.consumed_datetime,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

CREATE TRIGGER trg_inventory_items_au AFTER UPDATE ON inventory_items
FOR EACH ROW
BEGIN
    INSERT INTO inventory_items_audit
        (id, account_id, catalog_item_id, item_name, item_type, item_effect, applicable_challenge_scope,
         order_id, status, max_charges, remaining_uses,
         reserved_challenge_id, consumed_challenge_id, consumed_datetime,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.catalog_item_id, NEW.item_name, NEW.item_type, NEW.item_effect, NEW.applicable_challenge_scope,
         NEW.order_id, NEW.status, NEW.max_charges, NEW.remaining_uses,
         NEW.reserved_challenge_id, NEW.consumed_challenge_id, NEW.consumed_datetime,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

-- ---- coin_holds ----
CREATE TRIGGER trg_coin_holds_ai AFTER INSERT ON coin_holds
FOR EACH ROW
BEGIN
    INSERT INTO coin_holds_audit
        (id, account_id, student_id, course_id, order_id, order_type, amount, status, expires_at,
         release_reason,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.student_id, NEW.course_id, NEW.order_id, NEW.order_type, NEW.amount, NEW.status, NEW.expires_at,
         NEW.release_reason,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

CREATE TRIGGER trg_coin_holds_au AFTER UPDATE ON coin_holds
FOR EACH ROW
BEGIN
    INSERT INTO coin_holds_audit
        (id, account_id, student_id, course_id, order_id, order_type, amount, status, expires_at,
         release_reason,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.student_id, NEW.course_id, NEW.order_id, NEW.order_type, NEW.amount, NEW.status, NEW.expires_at,
         NEW.release_reason,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

-- ---- life_holds ----
CREATE TRIGGER trg_life_holds_ai AFTER INSERT ON life_holds
FOR EACH ROW
BEGIN
    INSERT INTO life_holds_audit
        (id, account_id, student_id, course_id, challenge_id, quantity, status, expires_at, release_reason,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.student_id, NEW.course_id, NEW.challenge_id, NEW.quantity, NEW.status, NEW.expires_at, NEW.release_reason,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

CREATE TRIGGER trg_life_holds_au AFTER UPDATE ON life_holds
FOR EACH ROW
BEGIN
    INSERT INTO life_holds_audit
        (id, account_id, student_id, course_id, challenge_id, quantity, status, expires_at, release_reason,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.student_id, NEW.course_id, NEW.challenge_id, NEW.quantity, NEW.status, NEW.expires_at, NEW.release_reason,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

-- ---- outbox_events (solo cambia published_at) ----
CREATE TRIGGER trg_outbox_events_ai AFTER INSERT ON outbox_events
FOR EACH ROW
BEGIN
    INSERT INTO outbox_events_audit
        (id, event_id, aggregate_type, aggregate_id, partition_key, event_type, payload, published_at,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.event_id, NEW.aggregate_type, NEW.aggregate_id, NEW.partition_key, NEW.event_type, NEW.payload, NEW.published_at,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

CREATE TRIGGER trg_outbox_events_au AFTER UPDATE ON outbox_events
FOR EACH ROW
BEGIN
    INSERT INTO outbox_events_audit
        (id, event_id, aggregate_type, aggregate_id, partition_key, event_type, payload, published_at,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.event_id, NEW.aggregate_type, NEW.aggregate_id, NEW.partition_key, NEW.event_type, NEW.payload, NEW.published_at,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

-- ---- processed_events ----
CREATE TRIGGER trg_processed_events_ai AFTER INSERT ON processed_events
FOR EACH ROW
BEGIN
    INSERT INTO processed_events_audit
        (event_id, event_type, source_service, processed_at, result_payload,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.event_id, NEW.event_type, NEW.source_service, NEW.processed_at, NEW.result_payload,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

DELIMITER ;
