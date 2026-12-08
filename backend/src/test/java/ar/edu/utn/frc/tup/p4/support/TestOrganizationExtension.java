package ar.edu.utn.frc.tup.p4.support;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * Runs each test inside a test organization, the way a tenant request would:
 * an account or an archive job is only born inside an organization. Covers the
 * test thread only; a test that starts its own threads opens the scope in them.
 */
public class TestOrganizationExtension implements BeforeEachCallback, AfterEachCallback {

    private static final ExtensionContext.Namespace NAMESPACE =
            ExtensionContext.Namespace.create(TestOrganizationExtension.class);

    @Override
    public void beforeEach(ExtensionContext context) {
        context.getStore(NAMESPACE).put(OrganizationContext.Scope.class,
                OrganizationContext.open(TestOrganizations.TEST_ORGANIZATION_ID));
    }

    @Override
    public void afterEach(ExtensionContext context) {
        OrganizationContext.Scope scope = context.getStore(NAMESPACE)
                .remove(OrganizationContext.Scope.class, OrganizationContext.Scope.class);
        if (scope != null) {
            scope.close();
        }
    }
}
