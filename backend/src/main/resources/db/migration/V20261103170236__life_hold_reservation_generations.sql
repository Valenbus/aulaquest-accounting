-- A technical release ends one hold; a later generation gets a distinct hold.
-- Generation zero is reserved for pre-existing and legacy reservations.
ALTER TABLE life_holds
    ADD COLUMN reservation_generation INT NOT NULL DEFAULT 0 AFTER challenge_id,
    MODIFY release_reason ENUM('CHALLENGE_APPROVED','SHIELD_APPLIED','ACCOUNT_DEACTIVATED',
        'CHALLENGE_ABORTED','STALE_RESERVATION','TECHNICAL_RESERVATION_RELEASE') NULL,
    DROP INDEX uq_life_holds_account_challenge,
    ADD UNIQUE KEY uq_life_holds_account_challenge_generation (account_id, challenge_id, reservation_generation),
    ADD UNIQUE KEY uq_life_holds_pending_attempt
        ((CASE WHEN status = 'PENDING' THEN account_id END),
         (CASE WHEN status = 'PENDING' THEN challenge_id END)),
    ADD CONSTRAINT chk_life_holds_reservation_generation CHECK (reservation_generation >= 0);

ALTER TABLE life_holds_audit
    ADD COLUMN reservation_generation INT NOT NULL DEFAULT 0 AFTER challenge_id,
    MODIFY release_reason ENUM('CHALLENGE_APPROVED','SHIELD_APPLIED','ACCOUNT_DEACTIVATED',
        'CHALLENGE_ABORTED','STALE_RESERVATION','TECHNICAL_RESERVATION_RELEASE') NULL;

DROP TRIGGER IF EXISTS trg_life_holds_ai;
DROP TRIGGER IF EXISTS trg_life_holds_au;

DELIMITER $$
CREATE TRIGGER trg_life_holds_ai AFTER INSERT ON life_holds
FOR EACH ROW
BEGIN
    INSERT INTO life_holds_audit
        (id, account_id, student_id, course_id, challenge_id, reservation_generation, quantity, status, release_reason,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.student_id, NEW.course_id, NEW.challenge_id, NEW.reservation_generation,
         NEW.quantity, NEW.status, NEW.release_reason, NEW.created_datetime, NEW.created_user,
         NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$
CREATE TRIGGER trg_life_holds_au AFTER UPDATE ON life_holds
FOR EACH ROW
BEGIN
    INSERT INTO life_holds_audit
        (id, account_id, student_id, course_id, challenge_id, reservation_generation, quantity, status, release_reason,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.student_id, NEW.course_id, NEW.challenge_id, NEW.reservation_generation,
         NEW.quantity, NEW.status, NEW.release_reason, NEW.created_datetime, NEW.created_user,
         NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$
DELIMITER ;
