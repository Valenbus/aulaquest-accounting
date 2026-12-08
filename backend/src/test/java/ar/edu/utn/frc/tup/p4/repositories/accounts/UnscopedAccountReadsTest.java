package ar.edu.utn.frc.tup.p4.repositories.accounts;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #590: an account read that sees every organization without saying so leaves a WARN. */
class UnscopedAccountReadsTest {

    private final UnscopedAccountReads reads = new UnscopedAccountReads();

    @Test
    void aReadWithoutAScopeWarnsOnceNamingTheReadAndItsCaller() {
        try (LogCapture captured = LogCapture.start(UnscopedAccountReads.class, Level.WARN)) {
            reads.filteredByOrganization("findByKey");
            reads.filteredByOrganization("findByKey");

            List<String> warnings = captured.messages();
            assertEquals(1, warnings.size(), "the same read from the same caller is reported once");
            assertTrue(warnings.get(0).contains("findByKey"), warnings.get(0));
            assertTrue(warnings.get(0).contains(UnscopedAccountReadsTest.class.getName()), warnings.get(0));
        }
    }

    @Test
    void aReadInsideAnOrganizationOrGlobalWorkDoesNotWarn() {
        try (LogCapture captured = LogCapture.start(UnscopedAccountReads.class, Level.WARN)) {
            try (OrganizationContext.Scope ignored = OrganizationContext.open(TestOrganizations.TEST_ORGANIZATION_ID)) {
                reads.filteredByOrganization("findById");
            }
            try (OrganizationContext.Scope ignored = OrganizationContext.withoutOrganization()) {
                reads.filteredByOrganization("findById");
                reads.filteredByOrganization("findAllAccountIds");
            }

            assertEquals(List.of(), captured.messages());
        }
    }

    @Test
    void eachReadIsReportedApart() {
        try (LogCapture captured = LogCapture.start(UnscopedAccountReads.class, Level.WARN)) {
            reads.filteredByOrganization("findAllAccountIds");
            reads.filteredByOrganization("findReconciliationSnapshots");

            assertEquals(2, captured.lines(Level.WARN).size());
        }
    }
}
