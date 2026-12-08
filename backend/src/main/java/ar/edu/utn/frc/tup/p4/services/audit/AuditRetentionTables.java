package ar.edu.utn.frc.tup.p4.services.audit;

import java.util.List;
import java.util.Map;

/**
 * Que tablas de auditoria alcanza la retencion y como se llega desde cada una a
 * su cohorte (docs/observability/audit.md, "Retencion"). La lista es fija: una
 * espejo nueva se suma aca, vinculada o excluida con su motivo, en el PR que la
 * crea. Lo controla AuditRetentionMySqlIntegrationTest contra el esquema real.
 */
public final class AuditRetentionTables {

    /** Tablas que se borran al vencer su cohorte, en orden alfabetico. */
    public static final List<Table> COVERED = List.of(
            new Table("audit_entries", Link.ACCOUNT_ID),
            new Table("audit_entries_audit", Link.ACCOUNT_ID),
            new Table("challenge_life_outcomes_audit", Link.ACCOUNT_ID),
            new Table("challenge_result_revisions_audit", Link.ACCOUNT_ID),
            new Table("challenge_settlements_audit", Link.ACCOUNT_ID),
            new Table("cohort_archive_jobs_audit", Link.COHORT),
            new Table("coin_holds_audit", Link.ACCOUNT_ID),
            new Table("coins_ledgers_audit", Link.ACCOUNT_ID),
            new Table("inventory_item_transitions_audit", Link.ACCOUNT_ID),
            new Table("inventory_items_audit", Link.ACCOUNT_ID),
            new Table("life_holds_audit", Link.ACCOUNT_ID),
            new Table("lives_ledgers_audit", Link.ACCOUNT_ID),
            new Table("revoked_orders_audit", Link.ACCOUNT_ID),
            new Table("student_accounts_audit", Link.ACCOUNT));

    /** Tablas de auditoria que la retencion no toca, con el motivo. */
    public static final Map<String, String> EXCLUDED = Map.of(
            "outbox_events_audit", "technical: events, not a cohort",
            "processed_events_audit", "technical: consumed messages, not a cohort");

    /** Como se vincula una fila de auditoria con su cohorte. */
    public enum Link {
        /** account_id apunta a la cuenta, y la cuenta tiene su cohorte. */
        ACCOUNT_ID("account_id"),
        /** La fila es de la cuenta misma: su id es el de la cuenta. */
        ACCOUNT("id"),
        /** La fila nombra directamente la cohorte. */
        COHORT("course_cohort_id");

        /** Columna del vinculo. */
        private final String linkColumn;

        Link(String column) {
            this.linkColumn = column;
        }

        /**
         * Columna de la tabla de auditoria que lleva el vinculo.
         * @return el nombre de la columna
         */
        public String column() {
            return linkColumn;
        }
    }

    /**
     * Una tabla que la retencion alcanza.
     * @param name nombre de la tabla en el esquema
     * @param link como se llega a su cohorte
     */
    public record Table(String name, Link link) {
    }

    private AuditRetentionTables() {
    }
}
