-- =============================================================================
-- Revert of the reservation round protocol (issue #513). The protocol never ran
-- (the flag stayed off since PR #437) and is dropped: one life hold per account
-- and attempt, as before. V20261103170236, V20261103171353, V20261103183000,
-- V20261104090000 and V20261104100000 are already merged: they are not edited,
-- this one undoes them.
--
-- It never archives or deletes data on its own. If an environment used rounds,
-- the guard below stops the migration with a message and it must be reviewed by
-- hand first. The guard checks the audit mirrors too: dropping their column
-- would lose that history without a word.
-- Needs the same privilege as the audit triggers (log_bin_trust_function_creators
-- or SUPER): it creates a temporary procedure and then drops it.
-- =============================================================================
DROP PROCEDURE IF EXISTS revert_round_protocol_guard;

DELIMITER $$
CREATE PROCEDURE revert_round_protocol_guard()
BEGIN
    IF EXISTS (SELECT 1 FROM life_holds WHERE reservation_generation <> 0)
       OR EXISTS (SELECT 1 FROM life_holds_audit WHERE reservation_generation <> 0) THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'Round protocol revert: life_holds with reservation_generation <> 0';
    END IF;
    IF EXISTS (SELECT 1 FROM life_holds GROUP BY account_id, challenge_id HAVING COUNT(*) > 1) THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'Round protocol revert: several life_holds for one account and attempt';
    END IF;
    IF EXISTS (SELECT 1 FROM life_holds WHERE release_reason = 'TECHNICAL_RESERVATION_RELEASE')
       OR EXISTS (SELECT 1 FROM life_holds_audit WHERE release_reason = 'TECHNICAL_RESERVATION_RELEASE') THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'Round protocol revert: life_holds released with TECHNICAL_RESERVATION_RELEASE';
    END IF;
    IF EXISTS (SELECT 1 FROM inventory_items WHERE reservation_generation IS NOT NULL)
       OR EXISTS (SELECT 1 FROM inventory_items_audit WHERE reservation_generation IS NOT NULL)
       OR EXISTS (SELECT 1 FROM inventory_item_transitions WHERE reservation_generation IS NOT NULL)
       OR EXISTS (SELECT 1 FROM inventory_item_transitions_audit WHERE reservation_generation IS NOT NULL) THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'Round protocol revert: inventory rows with a reservation_generation';
    END IF;
    IF EXISTS (SELECT 1 FROM challenge_reservation_markers) THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'Round protocol revert: challenge_reservation_markers has rows';
    END IF;
END$$
DELIMITER ;

CALL revert_round_protocol_guard();
DROP PROCEDURE revert_round_protocol_guard;

-- The triggers list the columns one by one (V10): they go first and come back
-- at the end without reservation_generation.
DROP TRIGGER IF EXISTS trg_life_holds_ai;
DROP TRIGGER IF EXISTS trg_life_holds_au;
DROP TRIGGER IF EXISTS trg_inventory_items_ai;
DROP TRIGGER IF EXISTS trg_inventory_items_au;
DROP TRIGGER IF EXISTS trg_inventory_item_transitions_ai;

-- life_holds: back to one hold per account and attempt.
ALTER TABLE life_holds
    DROP CHECK chk_life_holds_reservation_generation;

ALTER TABLE life_holds
    DROP INDEX uq_life_holds_pending_attempt,
    DROP INDEX uq_life_holds_account_challenge_generation,
    ADD UNIQUE KEY uq_life_holds_account_challenge (account_id, challenge_id),
    DROP COLUMN reservation_generation,
    MODIFY release_reason ENUM('CHALLENGE_APPROVED','SHIELD_APPLIED','ACCOUNT_DEACTIVATED',
        'CHALLENGE_ABORTED','STALE_RESERVATION') NULL;

ALTER TABLE life_holds_audit
    DROP COLUMN reservation_generation,
    MODIFY release_reason ENUM('CHALLENGE_APPROVED','SHIELD_APPLIED','ACCOUNT_DEACTIVATED',
        'CHALLENGE_ABORTED','STALE_RESERVATION') NULL;

-- inventory_items and its history.
ALTER TABLE inventory_items
    DROP CHECK chk_inventory_items_reservation_generation;

ALTER TABLE inventory_items
    DROP COLUMN reservation_generation;

ALTER TABLE inventory_items_audit
    DROP COLUMN reservation_generation;

ALTER TABLE inventory_item_transitions
    DROP CHECK chk_inventory_item_transitions_reservation_generation;

-- The unique key goes back to the one of V20261027120000. The FK of item_id keeps
-- its own KEY (idx_inventory_item_transitions_item).
ALTER TABLE inventory_item_transitions
    DROP INDEX uq_inventory_item_transitions_item_challenge_type,
    ADD UNIQUE KEY uq_inventory_item_transitions_item_challenge_type
        (item_id, (COALESCE(challenge_id, '')), transition_type, (COALESCE(result_revision, 0))),
    DROP COLUMN reservation_generation;

ALTER TABLE inventory_item_transitions_audit
    DROP COLUMN reservation_generation;

-- The round markers and their mirror; the triggers fall with the tables.
DROP TABLE challenge_reservation_markers_audit;
DROP TABLE challenge_reservation_markers;

DELIMITER $$
CREATE TRIGGER trg_life_holds_ai AFTER INSERT ON life_holds
FOR EACH ROW
BEGIN
    INSERT INTO life_holds_audit
        (id, account_id, student_id, course_id, challenge_id, quantity, status, release_reason,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.student_id, NEW.course_id, NEW.challenge_id,
         NEW.quantity, NEW.status, NEW.release_reason, NEW.created_datetime, NEW.created_user,
         NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$
CREATE TRIGGER trg_life_holds_au AFTER UPDATE ON life_holds
FOR EACH ROW
BEGIN
    INSERT INTO life_holds_audit
        (id, account_id, student_id, course_id, challenge_id, quantity, status, release_reason,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.student_id, NEW.course_id, NEW.challenge_id,
         NEW.quantity, NEW.status, NEW.release_reason, NEW.created_datetime, NEW.created_user,
         NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$
CREATE TRIGGER trg_inventory_items_ai AFTER INSERT ON inventory_items
FOR EACH ROW
BEGIN
    INSERT INTO inventory_items_audit
        (id, account_id, catalog_item_id, item_name, item_type, item_effect, applicable_challenge_scope,
         usable_in_exams, icon_shape, icon_variant, consumption_rule, multiplier, order_id, status, max_charges,
         remaining_uses, duration_minutes, expires_datetime, equipped_row, reserved_challenge_id,
         consumed_challenge_id, consumed_datetime, created_datetime, created_user,
         last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.catalog_item_id, NEW.item_name, NEW.item_type, NEW.item_effect,
         NEW.applicable_challenge_scope, NEW.usable_in_exams, NEW.icon_shape, NEW.icon_variant,
         NEW.consumption_rule, NEW.multiplier, NEW.order_id, NEW.status, NEW.max_charges, NEW.remaining_uses,
         NEW.duration_minutes, NEW.expires_datetime, NEW.equipped_row, NEW.reserved_challenge_id,
         NEW.consumed_challenge_id, NEW.consumed_datetime, NEW.created_datetime,
         NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$
CREATE TRIGGER trg_inventory_items_au AFTER UPDATE ON inventory_items
FOR EACH ROW
BEGIN
    INSERT INTO inventory_items_audit
        (id, account_id, catalog_item_id, item_name, item_type, item_effect, applicable_challenge_scope,
         usable_in_exams, icon_shape, icon_variant, consumption_rule, multiplier, order_id, status, max_charges,
         remaining_uses, duration_minutes, expires_datetime, equipped_row, reserved_challenge_id,
         consumed_challenge_id, consumed_datetime, created_datetime, created_user,
         last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.catalog_item_id, NEW.item_name, NEW.item_type, NEW.item_effect,
         NEW.applicable_challenge_scope, NEW.usable_in_exams, NEW.icon_shape, NEW.icon_variant,
         NEW.consumption_rule, NEW.multiplier, NEW.order_id, NEW.status, NEW.max_charges, NEW.remaining_uses,
         NEW.duration_minutes, NEW.expires_datetime, NEW.equipped_row, NEW.reserved_challenge_id,
         NEW.consumed_challenge_id, NEW.consumed_datetime, NEW.created_datetime,
         NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$
CREATE TRIGGER trg_inventory_item_transitions_ai AFTER INSERT ON inventory_item_transitions
FOR EACH ROW
BEGIN
    INSERT INTO inventory_item_transitions_audit
        (id, account_id, item_id, challenge_id, transition_type, from_status, to_status, charge_spent,
         remaining_uses_after, result_revision, created_datetime, created_user,
         last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.item_id, NEW.challenge_id, NEW.transition_type, NEW.from_status,
         NEW.to_status, NEW.charge_spent, NEW.remaining_uses_after, NEW.result_revision,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$
DELIMITER ;
