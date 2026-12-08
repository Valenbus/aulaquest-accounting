package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrganizationContextTest {
    private static final String TEST_ORGANIZATION = TestOrganizations.TEST_ORGANIZATION_ID;
    private static final String OTHER = "7B1F9A2C-3D4E-4F50-8A6B-9C0D1E2F3A4B";

    @AfterEach
    void nothingLeaks() {
        assertEquals(Optional.empty(), OrganizationContext.current());
        assertFalse(OrganizationContext.isGlobal());
    }

    @Test
    void noScopeMeansNoOrganizationAndNoWriteCanHappen() {
        assertEquals(Optional.empty(), OrganizationContext.current());
        assertThrows(IllegalStateException.class, OrganizationContext::require);
    }

    @Test
    void aScopeIsCurrentUntilClosedAndRestoresTheOneBefore() {
        try (OrganizationContext.Scope outer = OrganizationContext.open(TEST_ORGANIZATION)) {
            assertEquals(TEST_ORGANIZATION, OrganizationContext.require());
            try (OrganizationContext.Scope inner = OrganizationContext.open(OTHER)) {
                assertEquals(OTHER.toLowerCase(java.util.Locale.ROOT), OrganizationContext.require());
            }
            assertEquals(Optional.of(TEST_ORGANIZATION), OrganizationContext.current());
        }
    }

    @Test
    void explicitlyGlobalWorkHasNoOrganizationAndRestoresThePreviousScope() {
        try (OrganizationContext.Scope outer = OrganizationContext.open(TEST_ORGANIZATION)) {
            try (OrganizationContext.Scope global = OrganizationContext.withoutOrganization()) {
                assertEquals(Optional.empty(), OrganizationContext.current());
            }
            assertEquals(Optional.of(TEST_ORGANIZATION), OrganizationContext.current());
        }
    }

    // #590: forgetting to open a scope and clearing it on purpose are told apart.
    @Test
    void onlyExplicitlyGlobalWorkIsGlobalAndAScopeOpenedInsideItIsNot() {
        assertFalse(OrganizationContext.isGlobal(), "no scope is not global work");
        try (OrganizationContext.Scope global = OrganizationContext.withoutOrganization()) {
            assertTrue(OrganizationContext.isGlobal());
            assertThrows(IllegalStateException.class, OrganizationContext::require);
            try (OrganizationContext.Scope inner = OrganizationContext.open(TEST_ORGANIZATION)) {
                assertFalse(OrganizationContext.isGlobal());
                assertEquals(TEST_ORGANIZATION, OrganizationContext.require());
            }
            assertTrue(OrganizationContext.isGlobal());
            assertEquals(Optional.empty(), OrganizationContext.current());
        }
        try (OrganizationContext.Scope outer = OrganizationContext.open(TEST_ORGANIZATION)) {
            assertFalse(OrganizationContext.isGlobal());
        }
    }

    @Test
    void globalWorkRunsWithoutAnOrganizationAndRestoresTheOneBefore() {
        try (OrganizationContext.Scope outer = OrganizationContext.open(TEST_ORGANIZATION)) {
            boolean ranGlobal = OrganizationContext.withoutOrganization(
                    () -> OrganizationContext.isGlobal() && OrganizationContext.current().isEmpty());

            assertTrue(ranGlobal);
            assertEquals(Optional.of(TEST_ORGANIZATION), OrganizationContext.current());
        }
        assertThrows(IllegalStateException.class, () -> OrganizationContext.withoutOrganization(() -> {
            throw new IllegalStateException("the work failed");
        }));
    }

    @Test
    void onlyACanonicalUuidIsAnOrganization() {
        assertTrue(OrganizationContext.isValid(TEST_ORGANIZATION));
        assertTrue(OrganizationContext.isValid(OTHER));
        assertFalse(OrganizationContext.isValid(null));
        assertFalse(OrganizationContext.isValid("tup"));
        assertFalse(OrganizationContext.isValid("00000000000040008000000000000001"));
        assertFalse(OrganizationContext.isValid(TEST_ORGANIZATION + " "));
        assertThrows(IllegalArgumentException.class, () -> OrganizationContext.open("tup"));
    }
}
