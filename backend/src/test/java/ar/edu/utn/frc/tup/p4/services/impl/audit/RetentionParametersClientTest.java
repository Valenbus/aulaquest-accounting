package ar.edu.utn.frc.tup.p4.services.impl.audit;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.audit.RetentionParameters;
import ar.edu.utn.frc.tup.p4.exceptions.audit.InvalidRetentionParameterException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Details;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Reason;
import ar.edu.utn.frc.tup.p4.services.gateway.GatewayClient;
import ar.edu.utn.frc.tup.p4.services.gateway.ServiceTarget;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Reads an organization's effective PAR-16 from Backoffice. There is no local default: an unusable
 * response fails the run closed, so retention deletes nothing for that organization. PAR-17 is not
 * requested because there is no warning period.
 */
class RetentionParametersClientTest {
    private static final String PATH = "/api/backoffice/parameters/{key}/effective?organization_id={organizationId}";
    private static final String ORG = "11111111-1111-4111-8111-111111111111";
    private static final String OTHER_ORG = "22222222-2222-4222-8222-222222222222";

    private final GatewayClient gateway = mock(GatewayClient.class);
    private final RetentionParametersClient client = new RetentionParametersClient(gateway, new ObjectMapper());

    /** The job opens the organization's context before asking; the tests do the same. */
    private OrganizationContext.Scope scope;

    @BeforeEach
    void openTheOrganizationContext() {
        scope = OrganizationContext.open(ORG);
    }

    @AfterEach
    void closeTheOrganizationContext() {
        scope.close();
    }

    private void backofficeAnswers(String key, String body) {
        when(gateway.get(ServiceTarget.BACKOFFICE_PARAMETERS, PATH, String.class, key, ORG)).thenReturn(body);
    }

    private void backofficeAnswersYears(String years) {
        backofficeAnswers("PAR-16", "{\"key\":\"PAR-16\",\"version\":1,\"value\":" + years + "}");
    }

    @Test
    @DisplayName("Reads PAR-16 years and does not request PAR-17")
    void readsTheRetentionYearsOnly() {
        backofficeAnswersYears("5");

        assertThat(client.fetch()).isEqualTo(new RetentionParameters(5));
        verify(gateway, never()).get(ServiceTarget.BACKOFFICE_PARAMETERS, PATH, String.class, "PAR-17", ORG);
    }

    @Test
    @DisplayName("Rejects values that are not whole numbers")
    void aValueThatIsNotAWholeNumberIsRejected() {
        for (String value : new String[] {"\"5\"", "5.5", "{\"years\":5}", "null"}) {
            backofficeAnswersYears(value);

            assertThatThrownBy(() -> client.fetch()).as(value).isInstanceOf(InvalidRetentionParameterException.class);
        }
    }

    @Test
    @DisplayName("Rejects a zero-year retention period")
    void zeroYearsIsRejected() {
        backofficeAnswersYears("0");

        assertThatThrownBy(() -> client.fetch()).isInstanceOf(InvalidRetentionParameterException.class);
    }

    @Test
    @DisplayName("Rejects another parameter key or a non-JSON response")
    void anotherKeyOrNotJsonIsRejected() {
        backofficeAnswers("PAR-16", "{\"key\":\"PAR-15\",\"version\":1,\"value\":5}");
        assertThatThrownBy(() -> client.fetch()).isInstanceOf(InvalidRetentionParameterException.class);

        backofficeAnswers("PAR-16", "<html>Bad Gateway</html>");
        assertThatThrownBy(() -> client.fetch()).isInstanceOf(InvalidRetentionParameterException.class);
    }

    @Test
    @DisplayName("Propagates Gateway failures when Backoffice does not answer")
    void unreachableBackofficePropagatesTheGatewayFailure() {
        Details details = new Details(Reason.UNAVAILABLE, "Backoffice", "GET " + PATH, 503,
                "check Gateway and Backoffice availability");
        when(gateway.get(ServiceTarget.BACKOFFICE_PARAMETERS, PATH, String.class, "PAR-16", ORG))
                .thenThrow(new GatewayCallException(details, null));

        assertThatThrownBy(() -> client.fetch()).isInstanceOf(GatewayCallException.class);
    }

    @Test
    @DisplayName("Requests the effective value in the context the job opened, without opening another")
    void asksForTheEffectiveValueInsideTheOrganizationContext() {
        List<Optional<String>> seen = new ArrayList<>();
        when(gateway.get(ServiceTarget.BACKOFFICE_PARAMETERS, PATH, String.class, "PAR-16", ORG)).thenAnswer(call -> {
            seen.add(OrganizationContext.current());
            return "{\"key\":\"PAR-16\",\"organization_id\":\"" + ORG + "\",\"value\":7}";
        });

        assertThat(client.fetch()).isEqualTo(new RetentionParameters(7));

        assertThat(seen).containsExactly(Optional.of(ORG));
        assertThat(OrganizationContext.current()).contains(ORG);
    }

    @Test
    @DisplayName("It asks for the organization of the open context, and without one it does not call Backoffice")
    void theOrganizationIsTheOneOfTheOpenContext() {
        when(gateway.get(ServiceTarget.BACKOFFICE_PARAMETERS, PATH, String.class, "PAR-16", OTHER_ORG))
                .thenReturn("{\"key\":\"PAR-16\",\"organization_id\":\"" + OTHER_ORG + "\",\"value\":3}");
        scope.close();
        try (OrganizationContext.Scope other = OrganizationContext.open(OTHER_ORG)) {
            assertThat(client.fetch()).isEqualTo(new RetentionParameters(3));
        }
        assertThatThrownBy(() -> client.fetch()).isInstanceOf(IllegalStateException.class);
        verify(gateway, never()).get(ServiceTarget.BACKOFFICE_PARAMETERS, PATH, String.class, "PAR-16", ORG);
        scope = OrganizationContext.open(ORG);
    }

    @Test
    @DisplayName("Accepts a platform value and rejects another organization's value")
    void aPlatformValueIsUsedAndAnotherOrganizationsIsRejected() {
        backofficeAnswers("PAR-16", "{\"key\":\"PAR-16\",\"organization_id\":null,\"scope\":\"PLATFORM\",\"value\":5}");
        assertThat(client.fetch()).isEqualTo(new RetentionParameters(5));

        backofficeAnswers("PAR-16", "{\"key\":\"PAR-16\",\"organization_id\":\"" + OTHER_ORG + "\",\"value\":1}");
        assertThatThrownBy(() -> client.fetch()).isInstanceOf(InvalidRetentionParameterException.class);
    }

    @Test
    @DisplayName("Propagates a missing organization value without applying a local default")
    void noRetentionForTheOrganizationPropagatesAndHasNoDefault() {
        Details details = new Details(Reason.NOT_FOUND, "Backoffice", "GET " + PATH, 404, "no PAR-16");
        when(gateway.get(ServiceTarget.BACKOFFICE_PARAMETERS, PATH, String.class, "PAR-16", ORG))
                .thenThrow(new GatewayCallException(details, null));

        assertThatThrownBy(() -> client.fetch()).isInstanceOf(GatewayCallException.class);
    }
}
