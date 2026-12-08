package ar.edu.utn.frc.tup.archfixtures.audit;

import ar.edu.utn.frc.tup.p4.repositories.audit.AuditRetentionPurger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditRetentionTables;

/** Una clase que no es el job de retencion y borra auditoria con el purgador. */
public class FixtureAuditRowPurger {

    private final AuditRetentionPurger purger;

    public FixtureAuditRowPurger(AuditRetentionPurger purger) {
        this.purger = purger;
    }

    public int purge() {
        return purger.purgeBatch(AuditRetentionTables.COVERED.get(0), "any-organization", "any-cohort", 10);
    }
}
