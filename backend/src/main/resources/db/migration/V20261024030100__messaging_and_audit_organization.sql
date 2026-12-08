-- Organization ownership for messaging and audit rows.
-- Precondition: every environment is recreated from empty volumes before this
-- release. No environment keeps Flyway history for this service, staging and
-- production included, so the checksum change from editing this migration in
-- place is not reconciled with flyway repair. A database that already applied
-- this version fails validation and must be recreated; do not repair it.
-- Tenant rows are born with a required organization and no default. Do not backfill.
--
-- The parameter catalog publication and the global configuration-change event
-- are platform-wide. Their organization_id may be NULL, and CHECK constraints
-- permit that only for those event types. processed_events uses a technical key
-- plus separate unique indexes so tenant events remain deduplicated per
-- organization and the global event remains deduplicated without an organization.
-- Audit rows without an organization are limited to system actor rows.
--
-- The audit triggers enumerate their columns, so they are recreated to copy
-- organization_id. MySQL DDL is not transactional; if a migration fails after
-- dropping a trigger, restore that trigger before retrying the migration.

DROP TRIGGER trg_outbox_events_ai;
DROP TRIGGER trg_processed_events_ai;
DROP TRIGGER trg_audit_entries_ai;

ALTER TABLE outbox_events
    ADD COLUMN organization_id CHAR(36) NULL AFTER event_id,
    ADD CONSTRAINT chk_outbox_events_organization_scope CHECK (
        organization_id IS NOT NULL
        OR (aggregate_type = 'PARAMETER_CATALOG' AND event_type = 'PARAMETER_CATALOG_DECLARED')
    );
ALTER TABLE outbox_events_audit
    ADD COLUMN organization_id CHAR(36) NULL AFTER event_id,
    ADD CONSTRAINT chk_outbox_events_audit_organization_scope CHECK (
        organization_id IS NOT NULL
        OR (aggregate_type = 'PARAMETER_CATALOG' AND event_type = 'PARAMETER_CATALOG_DECLARED')
    );

-- The processed_events key change is split in two statements on purpose. Adding an
-- AUTO_INCREMENT column requires it to be a key in the same ALTER, so the primary key
-- swap stays together; the tenant column, the generated global key, the unique indexes
-- and the CHECK are added afterwards so a failure is easier to locate. MySQL DDL is not
-- transactional across statements: a failed migration leaves the table half-changed and
-- the database must be recreated (these migrations only run on empty volumes).
ALTER TABLE processed_events
    DROP PRIMARY KEY,
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT FIRST,
    ADD PRIMARY KEY (id);
ALTER TABLE processed_events
    ADD COLUMN organization_id CHAR(36) NULL AFTER id,
    ADD COLUMN global_event_id CHAR(36) GENERATED ALWAYS AS (
        CASE WHEN organization_id IS NULL THEN event_id ELSE NULL END
    ) STORED,
    ADD UNIQUE KEY uq_processed_events_organization_event (organization_id, event_id),
    ADD UNIQUE KEY uq_processed_events_global_event_id (global_event_id),
    ADD CONSTRAINT chk_processed_events_organization_scope CHECK (
        organization_id IS NOT NULL OR event_type = 'GLOBAL_CONFIGURATION_CHANGED'
    );
ALTER TABLE processed_events_audit
    ADD COLUMN id BIGINT NULL AFTER version,
    ADD COLUMN organization_id CHAR(36) NULL AFTER event_id,
    ADD COLUMN global_event_id CHAR(36) NULL AFTER organization_id,
    ADD CONSTRAINT chk_processed_events_audit_organization_scope CHECK (
        organization_id IS NOT NULL OR event_type = 'GLOBAL_CONFIGURATION_CHANGED'
    );

ALTER TABLE audit_entries
    ADD COLUMN organization_id CHAR(36) NULL AFTER id,
    ADD KEY idx_audit_entries_organization_created (organization_id, created_datetime),
    ADD CONSTRAINT chk_audit_entries_global_system_scope CHECK (
        organization_id IS NOT NULL OR actor_type = 'SYSTEM'
    );
ALTER TABLE audit_entries_audit
    ADD COLUMN organization_id CHAR(36) NULL AFTER id,
    ADD CONSTRAINT chk_audit_entries_audit_global_system_scope CHECK (
        organization_id IS NOT NULL OR actor_type = 'SYSTEM'
    );

DELIMITER $$

CREATE TRIGGER trg_outbox_events_ai AFTER INSERT ON outbox_events
FOR EACH ROW
BEGIN
    INSERT INTO outbox_events_audit
        (id, event_id, organization_id, aggregate_type, aggregate_id, partition_key, event_type, payload,
         traceparent, published_at, created_datetime, created_user, last_updated_datetime, last_updated_user,
         is_active)
    VALUES
        (NEW.id, NEW.event_id, NEW.organization_id, NEW.aggregate_type, NEW.aggregate_id, NEW.partition_key,
         NEW.event_type, NEW.payload, NEW.traceparent, NEW.published_at, NEW.created_datetime, NEW.created_user,
         NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

CREATE TRIGGER trg_processed_events_ai AFTER INSERT ON processed_events
FOR EACH ROW
BEGIN
    INSERT INTO processed_events_audit
        (id, organization_id, event_id, global_event_id, event_type, source_service, processed_at, result_payload,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.organization_id, NEW.event_id, NEW.global_event_id, NEW.event_type, NEW.source_service,
         NEW.processed_at, NEW.result_payload, NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime,
         NEW.last_updated_user, NEW.is_active);
END$$

CREATE TRIGGER trg_audit_entries_ai AFTER INSERT ON audit_entries
FOR EACH ROW
BEGIN
    INSERT INTO audit_entries_audit
        (id, organization_id, action, actor_type, actor, actor_role, account_id, reference, result, reason,
         details, trace_id, request_id, created_datetime, created_user, last_updated_datetime,
         last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.organization_id, NEW.action, NEW.actor_type, NEW.actor, NEW.actor_role, NEW.account_id,
         NEW.reference, NEW.result, NEW.reason, NEW.details, NEW.trace_id, NEW.request_id,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user,
         NEW.is_active);
END$$

DELIMITER ;
