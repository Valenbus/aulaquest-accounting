package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.InvalidLifeParameterResponseException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Details;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Reason;
import ar.edu.utn.frc.tup.p4.services.gateway.GatewayClient;
import ar.edu.utn.frc.tup.p4.services.gateway.ServiceTarget;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.CourseLifeParametersClient;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import ar.edu.utn.frc.tup.p4.support.TestOrganizationExtension;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The effective PAR-12 of one cohort, as Courses answers it (override or global). */
@ExtendWith(TestOrganizationExtension.class)
class CourseLifeParametersClientTest {
    private static final String PATH =
            "/api/course/course-cohorts/{courseCohortId}/parameters/{key}?organization_id={organizationId}";
    private static final String COHORT = "7d8c8f6e-6dd8-4b74-9dc5-9d6d1c2f5e10";

    private final GatewayClient gateway = mock(GatewayClient.class);
    private final CourseLifeParametersClient client = new CourseLifeParametersClient(gateway, new ObjectMapper());

    private void coursesAnswers(String body) {
        when(gateway.get(ServiceTarget.COURSE_PARAMETERS, PATH, String.class, COHORT, "PAR-12", TestOrganizations.TEST_ORGANIZATION_ID)).thenReturn(body);
    }

    private static String answer(String cohort, String key, String value, String revision) {
        return "{\"course_cohort_id\":\"" + cohort + "\",\"key\":\"" + key + "\",\"value\":" + value
                + ",\"global_version\":7,\"mode\":\"DEFAULT\",\"overridden\":false,"
                + "\"configuration_revision\":" + revision + "}";
    }

    @Test
    void readsTheGlobalValueAsCoursesResolvesIt() {
        coursesAnswers(answer(COHORT, "PAR-12", "{\"initial_lives\":3,\"max_lives\":5}", "4"));

        assertThat(client.fetch(COHORT)).isEqualTo(new LifeParameters(4, 3, 5));
    }

    @Test
    void assertsTheOrganizationToCourses() {
        coursesAnswers(answer(COHORT, "PAR-12", "{\"initial_lives\":3,\"max_lives\":5}", "4"));

        client.fetch(COHORT);

        verify(gateway).get(ServiceTarget.COURSE_PARAMETERS, PATH, String.class, COHORT, "PAR-12",
                TestOrganizations.TEST_ORGANIZATION_ID);
    }

    @Test
    void readsTheCohortOverrideWithoutLookingAtModeOrOverridden() {
        coursesAnswers("{\"course_cohort_id\":\"" + COHORT + "\",\"key\":\"PAR-12\","
                + "\"value\":{\"initial_lives\":5,\"max_lives\":8},\"global_version\":7,\"mode\":\"OVERRIDDEN\","
                + "\"overridden\":true,\"based_on_global_version\":6,"
                + "\"updated_by\":\"2db91e4f-a408-4b4f-85ec-a68804984cad\","
                + "\"updated_at\":\"2026-10-20T12:15:00\",\"configuration_revision\":5}");

        assertThat(client.fetch(COHORT)).isEqualTo(new LifeParameters(5, 5, 8));
    }

    @Test
    void extraFieldsInTheValueAndTheAnswerAreIgnored() {
        coursesAnswers("{\"course_cohort_id\":\"" + COHORT + "\",\"key\":\"PAR-12\",\"value\":{\"initial_lives\":2,"
                + "\"max_lives\":4,\"label\":\"vidas\",\"nested\":{\"x\":1}},\"configuration_revision\":3,"
                + "\"constraints\":{\"initial_min\":0},\"something_new\":true}");

        assertThat(client.fetch(COHORT)).isEqualTo(new LifeParameters(3, 2, 4));
    }

    @Test
    void aMissingRevisionIsVersionZero() {
        coursesAnswers("{\"course_cohort_id\":\"" + COHORT + "\",\"key\":\"PAR-12\","
                + "\"value\":{\"initial_lives\":2,\"max_lives\":2}}");

        assertThat(client.fetch(COHORT)).isEqualTo(new LifeParameters(0, 2, 2));
    }

    @Test
    void cohortAndKeyAreComparedIgnoringCase() {
        coursesAnswers(answer(COHORT.toUpperCase(), "par-12", "{\"initial_lives\":3,\"max_lives\":3}", "1"));

        assertThat(client.fetch(COHORT)).isEqualTo(new LifeParameters(1, 3, 3));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"initial_lives\":\"3\",\"max_lives\":5}",
        "{\"initial_lives\":3.5,\"max_lives\":5}",
        "{\"initial_lives\":-1,\"max_lives\":5}",
        "{\"initial_lives\":6,\"max_lives\":5}",
        "{\"initial_lives\":3}",
        "{\"initial_lives\":3,\"max_lives\":99999999999}",
        "null"
    })
    void anUnusableValueIsAnInvalidResponseThatKeepsTheRevision(String value) {
        coursesAnswers(answer(COHORT, "PAR-12", value, "4"));

        assertThatThrownBy(() -> client.fetch(COHORT))
                .isInstanceOfSatisfying(InvalidLifeParameterResponseException.class,
                        exception -> assertThat(exception.version()).isEqualTo(4));
    }

    @Test
    void theExampleShapeOfTheCoursesDocumentIsNotWhatBackofficeValidates() {
        // The integration document shows {"initial","maximum"}; Courses passes Backoffice's value through.
        coursesAnswers(answer(COHORT, "PAR-12", "{\"initial\":3,\"maximum\":5}", "4"));

        assertThatThrownBy(() -> client.fetch(COHORT)).isInstanceOf(InvalidLifeParameterResponseException.class);
    }

    @Test
    void anotherParameterKeyIsAnInvalidResponse() {
        coursesAnswers(answer(COHORT, "PAR-03", "{\"initial_lives\":3,\"max_lives\":5}", "4"));

        assertThatThrownBy(() -> client.fetch(COHORT)).isInstanceOf(InvalidLifeParameterResponseException.class);
    }

    @Test
    void anotherCohortIsAnInvalidResponse() {
        coursesAnswers(answer("11111111-1111-1111-1111-111111111111", "PAR-12",
                "{\"initial_lives\":3,\"max_lives\":5}", "4"));

        assertThatThrownBy(() -> client.fetch(COHORT)).isInstanceOf(InvalidLifeParameterResponseException.class);
    }

    @Test
    void aNullRevisionIsVersionZero() {
        coursesAnswers(answer(COHORT, "PAR-12", "{\"initial_lives\":3,\"max_lives\":5}", "null"));

        assertThat(client.fetch(COHORT)).isEqualTo(new LifeParameters(0, 3, 5));
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "99999999999999999999", "\"4\""})
    void anUnusableRevisionIsAnInvalidResponse(String revision) {
        coursesAnswers(answer(COHORT, "PAR-12", "{\"initial_lives\":3,\"max_lives\":5}", revision));

        assertThatThrownBy(() -> client.fetch(COHORT)).isInstanceOf(InvalidLifeParameterResponseException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"course_cohort_id\":\"" + COHORT + "\",\"value\":{\"initial_lives\":3,\"max_lives\":5}}",
        "{\"course_cohort_id\":\"" + COHORT + "\",\"key\":\" \",\"value\":{\"initial_lives\":3,\"max_lives\":5}}",
        "{\"course_cohort_id\":7,\"key\":\"PAR-12\",\"value\":{\"initial_lives\":3,\"max_lives\":5}}"
    })
    void aMissingOrBlankKeyOrCohortIsAnInvalidResponse(String body) {
        coursesAnswers(body);

        assertThatThrownBy(() -> client.fetch(COHORT)).isInstanceOf(InvalidLifeParameterResponseException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"<html>Bad Gateway</html>", "[]", "\"PAR-12\""})
    void anAnswerThatIsNotAnObjectIsAnInvalidResponse(String body) {
        coursesAnswers(body);

        assertThatThrownBy(() -> client.fetch(COHORT)).isInstanceOf(InvalidLifeParameterResponseException.class);
    }

    @Test
    void anAnswerWithoutBodyIsAnInvalidResponse() {
        coursesAnswers(null);

        assertThatThrownBy(() -> client.fetch(COHORT)).isInstanceOf(InvalidLifeParameterResponseException.class);
    }

    @Test
    void aRefusalOfCoursesPropagatesTheGatewayFailure() {
        // Courses answers 403 for a cohort that does not exist, is inactive, or without the scope.
        Details details = new Details(Reason.FORBIDDEN, "Courses", "GET " + PATH, 403,
                "check course.parameters.read in the needs of accounting-service");
        when(gateway.get(ServiceTarget.COURSE_PARAMETERS, PATH, String.class, COHORT, "PAR-12", TestOrganizations.TEST_ORGANIZATION_ID))
                .thenThrow(new GatewayCallException(details, null));

        assertThatThrownBy(() -> client.fetch(COHORT)).isInstanceOf(GatewayCallException.class);
    }
}
