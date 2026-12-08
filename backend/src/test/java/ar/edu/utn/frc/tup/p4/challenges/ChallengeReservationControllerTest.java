package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReservationResponse;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ItemFilter;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ReservedItem;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldStatus;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadyAbortedException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadySettledException;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.ItemNotAvailableException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.InsufficientLivesException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldAlreadyExistsException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldInvalidStateException;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeReservationService;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemSelectionFilter;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code POST .../challenge-reservations} behind the real security chain and the
 * real error handlers (this controller's own, and the global one). The use case
 * is mocked; its own behavior is covered by {@code ChallengeReservationServiceImplTest}.
 */
@SpringBootTest(properties = "app.challenges.reservations.enabled=true")
class ChallengeReservationControllerTest {

    private static final String PATH = "/api/accounting/courses/course-1/challenge-reservations";
    private static final String VALID_BODY = """
            {"student_id": "stu-1", "challenge_id": "chl-1", "challenge_type": "NORMAL",
             "content_type": "PRACTICAL", "life_at_stake": true}
            """;
    @Autowired
    private WebApplicationContext context;
    @MockitoBean
    private ChallengeReservationService challengeReservationService;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
    }

    // ---- who reaches this route ----------------------------------------------------------

    @Test
    void anAnonymousCallerIsRejected() throws Exception {
        mvc.perform(postWith(VALID_BODY)).andExpect(status().isUnauthorized());
        verifyNoInteractions(challengeReservationService);
    }

    @Test
    void aStudentIsForbidden() throws Exception {
        mvc.perform(asUser("00000000-0000-4000-8000-0000000000a1", "ALUMNO", VALID_BODY)).andExpect(status().isForbidden());
        verifyNoInteractions(challengeReservationService);
    }

    @Test
    void anAdministratorIsForbidden() throws Exception {
        mvc.perform(asUser("00000000-0000-4000-8000-0000000000ad", "ADMIN", VALID_BODY)).andExpect(status().isForbidden());
        verifyNoInteractions(challengeReservationService);
    }

    @Test
    void aServiceWithoutTheMsScopeIsNotAnIdentity() throws Exception {
        mvc.perform(postWith(VALID_BODY).header("X-Principal-Type", "service")
                        .header("X-Service-Id", "challenges-engine").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID).header("X-Service-Scopes", "reservations.write"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(challengeReservationService);
    }

    @Test
    void anInternalServiceWithTheMsScopeReaches() throws Exception {
        when(challengeReservationService.createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL", true,
                ItemSelectionFilter.none(), false))
                .thenReturn(sampleResponse());

        mvc.perform(asService(VALID_BODY)).andExpect(status().isCreated());
    }

    // ---- what a successful call answers ---------------------------------------------------

    @Test
    void createdReservationMatchesTheContractOfTheModel() throws Exception {
        when(challengeReservationService.createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL", true,
                ItemSelectionFilter.none(), false))
                .thenReturn(sampleResponse());

        mvc.perform(asService(VALID_BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.life_hold_id").value("lh-501"))
                .andExpect(jsonPath("$.student_id").value("stu-1"))
                .andExpect(jsonPath("$.course_id").value("course-1"))
                .andExpect(jsonPath("$.challenge_id").value("chl-1"))
                .andExpect(jsonPath("$.reserved_items", org.hamcrest.Matchers.hasSize(1)))
                .andExpect(jsonPath("$.reserved_items[0].effect").value("ABSORB_FAILURE"))
                .andExpect(jsonPath("$.reserved_items[0].item_instance_id").isNotEmpty());
    }

    @Test
    void theResponseCarriesOnlySnakeCaseKeys() throws Exception {
        when(challengeReservationService.createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL", true,
                ItemSelectionFilter.none(), false))
                .thenReturn(sampleResponse());

        mvc.perform(asService(VALID_BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.life_hold_id").value("lh-501"))
                .andExpect(jsonPath("$.lifeHoldId").doesNotExist())
                .andExpect(jsonPath("$.studentId").doesNotExist())
                .andExpect(jsonPath("$.courseId").doesNotExist())
                .andExpect(jsonPath("$.challengeId").doesNotExist())
                .andExpect(jsonPath("$.reservedItems").doesNotExist())
                .andExpect(jsonPath("$.reserved_items[0].itemInstanceId").doesNotExist());
    }

    @Test
    void aRequestInCamelCaseIs400() throws Exception {
        String camelCase = """
                {"studentId": "stu-1", "challengeId": "chl-1", "challengeType": "NORMAL",
                 "contentType": "PRACTICAL", "lifeAtStake": true}
                """;

        mvc.perform(asService(camelCase))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"));
        verifyNoInteractions(challengeReservationService);
    }

    @Test
    void aMissingRequiredFieldIs400() throws Exception {
        String incomplete = """
                {"challenge_id": "chl-1", "challenge_type": "NORMAL", "content_type": "PRACTICAL",
                 "life_at_stake": true}
                """;

        mvc.perform(asService(incomplete))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.message", org.hamcrest.Matchers.containsString("studentId")));
        verifyNoInteractions(challengeReservationService);
    }

    @Test
    void aChallengeIdLongerThanThirtySixCharactersIs400NamingTheField() throws Exception {
        mvc.perform(asService(bodyWith("stu-1", "a".repeat(37))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.message", containsString("challengeId")));
        verifyNoInteractions(challengeReservationService);
    }

    @Test
    void aStudentIdLongerThanThirtySixCharactersIs400NamingTheField() throws Exception {
        mvc.perform(asService(bodyWith("a".repeat(37), "chl-1")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.message", containsString("studentId")));
        verifyNoInteractions(challengeReservationService);
    }

    @Test
    void aChallengeIdOfExactlyThirtySixCharactersReachesTheService() throws Exception {
        String attempt = UUID.randomUUID().toString();
        when(challengeReservationService.createChallengeReservation("stu-1", "course-1", attempt, "PRACTICAL", true,
                ItemSelectionFilter.none(), false)).thenReturn(sampleResponse());

        mvc.perform(asService(bodyWith("stu-1", attempt))).andExpect(status().isCreated());
    }

    @Test
    void aMissingLifeAtStakeIs400() throws Exception {
        String withoutIt = """
                {"student_id": "stu-1", "challenge_id": "chl-1", "challenge_type": "NORMAL",
                 "content_type": "PRACTICAL"}
                """;

        mvc.perform(asService(withoutIt))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message", org.hamcrest.Matchers.containsString("lifeAtStake")));
        verifyNoInteractions(challengeReservationService);
    }

    @Test
    void aLifeAtStakeThatIsNotABooleanIs400() throws Exception {
        String notABoolean = """
                {"student_id": "stu-1", "challenge_id": "chl-1", "challenge_type": "NORMAL",
                 "content_type": "PRACTICAL", "life_at_stake": "maybe"}
                """;

        mvc.perform(asService(notABoolean))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"));
        verifyNoInteractions(challengeReservationService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"true\"", "\"false\"", "1", "0"})
    void aLifeAtStakeThatJacksonCouldCoerceIs400(String value) throws Exception {
        String coercible = """
                {"student_id": "stu-1", "challenge_id": "chl-1", "challenge_type": "NORMAL",
                 "content_type": "PRACTICAL", "life_at_stake": %s}
                """.formatted(value);

        mvc.perform(asService(coercible))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"));
        verifyNoInteractions(challengeReservationService);
    }

    @Test
    void withoutALifeAtStakeTheServiceIsCalledWithFalseAndTheLifeHoldIdIsNull() throws Exception {
        when(challengeReservationService.createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL", false,
                ItemSelectionFilter.none(), false))
                .thenReturn(new ChallengeReservationResponse(null, "stu-1", "course-1", "chl-1",
                        List.of(new ReservedItem(UUID.randomUUID(), "ABSORB_FAILURE", null))));
        String withoutLife = """
                {"student_id": "stu-1", "challenge_id": "chl-1", "challenge_type": "NORMAL",
                 "content_type": "PRACTICAL", "life_at_stake": false}
                """;

        mvc.perform(asService(withoutLife))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.life_hold_id").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.expiresAt").doesNotExist())
                .andExpect(jsonPath("$.expires_at").doesNotExist())
                .andExpect(jsonPath("$.reserved_items", org.hamcrest.Matchers.hasSize(1)));
    }

    // The rounds of PR #437 are gone: a body that still sends their fields is read
    // as a plain reservation and the unknown fields are ignored.
    @Test
    void aBodyWithTheDroppedRoundFieldsIsAcceptedAndIgnored() throws Exception {
        when(challengeReservationService.createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL", true,
                ItemSelectionFilter.none(), false)).thenReturn(sampleResponse());
        String body = """
                {"student_id": "stu-1", "challenge_id": "chl-1", "challenge_type": "NORMAL",
                 "content_type": "PRACTICAL", "life_at_stake": true,
                 "pinned_item_instance_ids": ["%s"], "reservation_generation": 1}
                """.formatted(UUID.randomUUID());

        mvc.perform(asService(body)).andExpect(status().isCreated());

        // The service is a mock and the response has no round fields, so the
        // body proves nothing: what matters is the plain call that was made.
        verify(challengeReservationService).createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL",
                true, ItemSelectionFilter.none(), false);
    }

    // ---- is_exam: optional boolean, never a text, a number or null -------------------------

    private static String withIsExam(String extra) {
        return """
                {"student_id": "stu-1", "challenge_id": "chl-1", "challenge_type": "NORMAL",
                 "content_type": "PRACTICAL", "life_at_stake": true%s}
                """.formatted(extra);
    }

    @ParameterizedTest
    @CsvSource({"'', false", "', \"is_exam\": true', true", "', \"is_exam\": false', false"})
    void isExamReachesTheServiceAndAbsentMeansFalse(String extra, boolean expected) throws Exception {
        when(challengeReservationService.createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL", true,
                ItemSelectionFilter.none(), expected)).thenReturn(sampleResponse());

        mvc.perform(asService(withIsExam(extra))).andExpect(status().isCreated());

        verify(challengeReservationService).createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL",
                true, ItemSelectionFilter.none(), expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"true\"", "\"false\"", "1", "0", "null", "{}", "[]"})
    void anIsExamThatIsNotABooleanIs400WithTheFixedShape(String value) throws Exception {
        mvc.perform(asService(withIsExam(", \"is_exam\": " + value)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.code").isNotEmpty())
                .andExpect(jsonPath("$.message").isNotEmpty());
        verifyNoInteractions(challengeReservationService);
    }

    @Test
    void anUnknownFieldInTheRootOfTheBodyIsIgnored() throws Exception {
        when(challengeReservationService.createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL", true,
                ItemSelectionFilter.none(), false)).thenReturn(sampleResponse());

        mvc.perform(asService(withIsExam(", \"something_new\": 7"))).andExpect(status().isCreated());
    }

    // ---- content_type and challenge_type: exact values only --------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"THEORETICAL", "PRACTICAL"})
    void everyContentTypeOfMotorReachesTheService(String contentType) throws Exception {
        when(challengeReservationService.createChallengeReservation("stu-1", "course-1", "chl-1", contentType, true,
                ItemSelectionFilter.none(), false)).thenReturn(sampleResponse());

        mvc.perform(asService(bodyWithTypes("NORMAL", contentType))).andExpect(status().isCreated());
    }

    @ParameterizedTest
    @ValueSource(strings = {"NORMAL", "LLM", "LIVES"})
    void everyChallengeTypeOfMotorReachesTheService(String challengeType) throws Exception {
        // A recovery (LIVES) never puts a life at stake (#515).
        boolean lifeAtStake = !"LIVES".equals(challengeType);
        when(challengeReservationService.createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL",
                lifeAtStake, ItemSelectionFilter.none(), false)).thenReturn(sampleResponse());

        mvc.perform(asService(bodyWithTypes(challengeType, "PRACTICAL").replace("true", String.valueOf(lifeAtStake))))
                .andExpect(status().isCreated());
    }

    @ParameterizedTest
    @ValueSource(strings = {"practical", "Practical", " PRACTICAL", "PRACTICAL ", "PRAC TICAL", "EXAM", "NORMAL"})
    void anUnknownContentTypeIs400NamingTheFieldAndNotTheValue(String contentType) throws Exception {
        mvc.perform(asService(bodyWithTypes("NORMAL", contentType)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.message").value(
                        "Request validation failed: contentType: must be THEORETICAL or PRACTICAL"));
        verifyNoInteractions(challengeReservationService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"normal", "Llm", " LIVES", "LIVES ", "RARO", "PRACTICAL"})
    void anUnknownChallengeTypeIs400NamingTheFieldAndNotTheValue(String challengeType) throws Exception {
        mvc.perform(asService(bodyWithTypes(challengeType, "PRACTICAL")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.message").value(
                        "Request validation failed: challengeType: must be NORMAL, LLM or LIVES"));
        verifyNoInteractions(challengeReservationService);
    }

    /** An empty or blank value fails only the pattern: one message per field. */
    @ParameterizedTest
    @ValueSource(strings = {"", " ", "   "})
    void anEmptyOrBlankTypeGivesASingleMessageForTheField(String blank) throws Exception {
        mvc.perform(asService(bodyWithTypes(blank, blank)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message", org.hamcrest.Matchers.anyOf(
                        org.hamcrest.Matchers.is("Request validation failed: challengeType: must be NORMAL, LLM or"
                                + " LIVES; contentType: must be THEORETICAL or PRACTICAL"),
                        org.hamcrest.Matchers.is("Request validation failed: contentType: must be THEORETICAL or"
                                + " PRACTICAL; challengeType: must be NORMAL, LLM or LIVES"))));
        verifyNoInteractions(challengeReservationService);
    }

    @Test
    void aMissingContentTypeIs400WithASingleMessage() throws Exception {
        String withoutIt = """
                {"student_id": "stu-1", "challenge_id": "chl-1", "challenge_type": "NORMAL",
                 "life_at_stake": true}
                """;

        mvc.perform(asService(withoutIt))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value("Request validation failed: contentType: must not be null"));
        verifyNoInteractions(challengeReservationService);
    }

    @Test
    void aMissingChallengeTypeIs400WithASingleMessage() throws Exception {
        String withoutIt = """
                {"student_id": "stu-1", "challenge_id": "chl-1", "content_type": "PRACTICAL",
                 "life_at_stake": true}
                """;

        mvc.perform(asService(withoutIt))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value("Request validation failed: challengeType: must not be null"));
        verifyNoInteractions(challengeReservationService);
    }

    // ---- item_filter (issue #188) ----------------------------------------------------------

    @Test
    void aRequestWithoutAnItemFilterCallsTheServiceWithTheNoneFilter() throws Exception {
        when(challengeReservationService.createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL", true,
                ItemSelectionFilter.none(), false)).thenReturn(sampleResponse());

        mvc.perform(asService(VALID_BODY)).andExpect(status().isCreated());

        verify(challengeReservationService).createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL",
                true, ItemSelectionFilter.none(), false);
    }

    @Test
    void aValidItemFilterReachesTheServiceWithItsThreeFields() throws Exception {
        ItemSelectionFilter expected = new ItemSelectionFilter(true, List.of("ABSORB_FAILURE"), 1);
        when(challengeReservationService.createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL", true,
                expected, false)).thenReturn(sampleResponse());

        mvc.perform(asService(withFilter("""
                {"items_allowed": true, "allowed_effects": ["ABSORB_FAILURE"], "max_items": 1}""")))
                .andExpect(status().isCreated());

        verify(challengeReservationService).createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL",
                true, expected, false);
    }

    @Test
    void anEmptyItemFilterObjectMeansNoRestriction() throws Exception {
        ItemSelectionFilter expected = new ItemSelectionFilter(null, null, null);
        when(challengeReservationService.createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL", true,
                expected, false)).thenReturn(sampleResponse());

        mvc.perform(asService(withFilter("{}"))).andExpect(status().isCreated());

        verify(challengeReservationService).createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL",
                true, expected, false);
    }

    @Test
    void anItemFilterWithAnUnknownFieldIsAccepted() throws Exception {
        when(challengeReservationService.createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL", true,
                new ItemSelectionFilter(false, null, null), false)).thenReturn(sampleResponse());

        mvc.perform(asService(withFilter("{\"items_allowed\": false, \"something_new\": 7}")))
                .andExpect(status().isCreated());

        verify(challengeReservationService).createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL",
                true, new ItemSelectionFilter(false, null, null), false);
    }

    @Test
    void tooManyAllowedEffectsIs400WithTheFixedShapeAndNamesTheField() throws Exception {
        String effects = java.util.stream.IntStream.rangeClosed(0, ItemFilter.MAX_ALLOWED_EFFECTS)
                .mapToObj(i -> "\"EFFECT_" + i + "\"")
                .collect(java.util.stream.Collectors.joining(", ", "[", "]"));

        mvc.perform(asService(withFilter("{\"allowed_effects\": " + effects + "}")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message", org.hamcrest.Matchers.containsString("itemFilter.allowedEffects")));
        verifyNoInteractions(challengeReservationService);
    }

    @Test
    void aNegativeMaxItemsIs400WithTheFixedShapeAndNamesTheField() throws Exception {
        mvc.perform(asService(withFilter("{\"max_items\": -1}")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message", org.hamcrest.Matchers.containsString("itemFilter.maxItems")));
        verifyNoInteractions(challengeReservationService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"\"", "\" \""})
    void aBlankAllowedEffectIs400NamingTheField(String blank) throws Exception {
        mvc.perform(asService(withFilter("{\"allowed_effects\": [\"ABSORB_FAILURE\", " + blank + "]}")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message", org.hamcrest.Matchers.containsString("allowedEffects")));
        verifyNoInteractions(challengeReservationService);
    }

    @Test
    void aNullAllowedEffectIs400() throws Exception {
        mvc.perform(asService(withFilter("{\"allowed_effects\": [null]}")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"));
        verifyNoInteractions(challengeReservationService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"true\"", "\"false\"", "1", "0"})
    void anItemsAllowedThatIsNotABooleanIs400(String value) throws Exception {
        mvc.perform(asService(withFilter("{\"items_allowed\": " + value + "}")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"));
        verifyNoInteractions(challengeReservationService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"1\"", "1.5", "1.0", "true", "[1]", "99999999999"})
    void aMaxItemsThatIsNotAnIntegerIs400(String value) throws Exception {
        mvc.perform(asService(withFilter("{\"max_items\": " + value + "}")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"));
        verifyNoInteractions(challengeReservationService);
    }

    @Test
    void anItemFilterInCamelCaseIsNotRead() throws Exception {
        ItemSelectionFilter ignored = new ItemSelectionFilter(null, null, null);
        when(challengeReservationService.createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL", true,
                ignored, false)).thenReturn(sampleResponse());

        mvc.perform(asService(withFilter("{\"itemsAllowed\": false, \"maxItems\": 0}")))
                .andExpect(status().isCreated());

        verify(challengeReservationService).createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL",
                true, ignored, false);
    }

    @Test
    void anExplicitNullInEveryItemFilterFieldMeansAbsent() throws Exception {
        ItemSelectionFilter absent = new ItemSelectionFilter(null, null, null);
        when(challengeReservationService.createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL", true,
                absent, false)).thenReturn(sampleResponse());

        mvc.perform(asService(withFilter(
                "{\"items_allowed\": null, \"allowed_effects\": null, \"max_items\": null}")))
                .andExpect(status().isCreated());

        verify(challengeReservationService).createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL",
                true, absent, false);
    }

    @Test
    void anExplicitNullItemFilterMeansNoFilter() throws Exception {
        when(challengeReservationService.createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL", true,
                ItemSelectionFilter.none(), false)).thenReturn(sampleResponse());

        mvc.perform(asService(withFilter("null"))).andExpect(status().isCreated());

        verify(challengeReservationService).createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL",
                true, ItemSelectionFilter.none(), false);
    }

    @Test
    void anItemFilterThatIsNotAnObjectIs400() throws Exception {
        mvc.perform(asService(withFilter("\"all\"")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"));
        verifyNoInteractions(challengeReservationService);
    }

    @Test
    void anUnreadableBodyIs400WithTheFixedRejectionShape() throws Exception {
        mvc.perform(asService("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"))
                .andExpect(jsonPath("$.message").exists());
        verifyNoInteractions(challengeReservationService);
    }

    // ---- how each rejection maps to {reason, code, message} -------------------------------

    @Test
    void anAccountNotFoundIs404WithTheFixedRejectionShape() throws Exception {
        when(challengeReservationService.createChallengeReservation(any(), any(), any(), any(), anyBoolean(), any(), anyBoolean()))
                .thenThrow(new AccountNotFoundException("stu-1", "course-1"));

        mvc.perform(asService(VALID_BODY))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.reason").value("ACCOUNT_NOT_FOUND"))
                .andExpect(jsonPath("$.code").value("ACCOUNTING_ACCOUNT_NOT_FOUND"))
                .andExpect(jsonPath("$.message").exists());
    }

    @Test
    void anInactiveAccountIs409() throws Exception {
        when(challengeReservationService.createChallengeReservation(any(), any(), any(), any(), anyBoolean(), any(), anyBoolean()))
                .thenThrow(new AccountInactiveException(UUID.randomUUID()));

        mvc.perform(asService(VALID_BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("ACCOUNT_INACTIVE"))
                .andExpect(jsonPath("$.code").value("ACCOUNTING_ACCOUNT_INACTIVE"));
    }

    @Test
    void insufficientLivesIs409WithTheSameReasonAsTheMotorContractExample() throws Exception {
        when(challengeReservationService.createChallengeReservation(any(), any(), any(), any(), anyBoolean(), any(), anyBoolean()))
                .thenThrow(new InsufficientLivesException(UUID.randomUUID(), 0));

        mvc.perform(asService(VALID_BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("INSUFFICIENT_LIVES"))
                .andExpect(jsonPath("$.code").value("ACCOUNTING_INSUFFICIENT_LIVES"));
    }

    @Test
    void aHoldAlreadyResolvedIs409WithAFixedMessage() throws Exception {
        UUID holdId = UUID.randomUUID();
        when(challengeReservationService.createChallengeReservation(any(), any(), any(), any(), anyBoolean(), any(), anyBoolean()))
                .thenThrow(new LifeHoldInvalidStateException(holdId, LifeHoldStatus.COMMITTED));

        mvc.perform(asService(VALID_BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("CHALLENGE_ALREADY_RESOLVED"))
                .andExpect(jsonPath("$.code").value("ACCOUNTING_CHALLENGE_ALREADY_RESOLVED"))
                .andExpect(jsonPath("$.message").value("Attempt is already resolved"))
                .andExpect(jsonPath("$.message").value(not(containsString(holdId.toString()))));
    }

    @Test
    void anAttemptWithASettlementIs409WithAFixedMessage() throws Exception {
        when(challengeReservationService.createChallengeReservation(any(), any(), any(), any(), anyBoolean(), any(), anyBoolean()))
                .thenThrow(new AttemptAlreadySettledException(UUID.randomUUID(), "chl-1"));

        mvc.perform(asService(VALID_BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("CHALLENGE_ALREADY_RESOLVED"))
                .andExpect(jsonPath("$.code").value("ACCOUNTING_CHALLENGE_ALREADY_RESOLVED"))
                .andExpect(jsonPath("$.message").value("Attempt is already resolved"));
    }

    @Test
    void anAttemptThatWasAbortedIs409WithAFixedMessage() throws Exception {
        when(challengeReservationService.createChallengeReservation(any(), any(), any(), any(), anyBoolean(), any(), anyBoolean()))
                .thenThrow(new AttemptAlreadyAbortedException(UUID.randomUUID(), "chl-1"));

        mvc.perform(asService(VALID_BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("CHALLENGE_ALREADY_RESOLVED"))
                .andExpect(jsonPath("$.message").value("Attempt is already resolved"));
    }

    @Test
    void twoSimultaneousRequestsForTheSameChallengeIs503() throws Exception {
        when(challengeReservationService.createChallengeReservation(any(), any(), any(), any(), anyBoolean(), any(), anyBoolean()))
                .thenThrow(new LifeHoldAlreadyExistsException(UUID.randomUUID(), "chl-1"));

        mvc.perform(asService(VALID_BODY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.reason").value("RESERVATION_IN_PROGRESS"))
                .andExpect(jsonPath("$.code").value("ACCOUNTING_RESERVATION_IN_PROGRESS"));
    }

    // HOLD-03 (#515): a lock wait timeout or deadlock is transient, and Motor
    // only retries on the exact reason RESERVATION_IN_PROGRESS.
    @Test
    void aLockFailureAnswersReservationInProgressWithRetryAfter() throws Exception {
        when(challengeReservationService.createChallengeReservation(any(), any(), any(), any(), anyBoolean(), any(), anyBoolean()))
                .thenThrow(new CannotAcquireLockException("Lock wait timeout exceeded"));

        mvc.perform(asService(VALID_BODY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .exists("Retry-After"))
                .andExpect(jsonPath("$.reason").value("RESERVATION_IN_PROGRESS"))
                .andExpect(jsonPath("$.code").value("ACCOUNTING_RESERVATION_IN_PROGRESS"))
                .andExpect(jsonPath("$.message").exists());
    }

    // HOLD-01 (#515): a recovery never puts a life at stake.
    @Test
    void aRecoveryWithLifeAtStakeIs400InvalidRequest() throws Exception {
        String body = VALID_BODY.replace("NORMAL", "LIVES");

        mvc.perform(asService(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.code").exists())
                .andExpect(jsonPath("$.message").exists());
        verifyNoInteractions(challengeReservationService);
    }

    @Test
    void aRecoveryWithoutLifeAtStakeIsAccepted() throws Exception {
        when(challengeReservationService.createChallengeReservation("stu-1", "course-1", "chl-1", "PRACTICAL", false,
                ItemSelectionFilter.none(), false))
                .thenReturn(sampleResponse());

        mvc.perform(asService(VALID_BODY.replace("NORMAL", "LIVES").replace("true", "false")))
                .andExpect(status().isCreated());
    }

    @Test
    void anItemThatStoppedBeingAvailableIs409NotA500() throws Exception {
        when(challengeReservationService.createChallengeReservation(any(), any(), any(), any(), anyBoolean(), any(), anyBoolean()))
                .thenThrow(new ItemNotAvailableException(List.of(UUID.randomUUID())));

        mvc.perform(asService(VALID_BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("ITEM_NOT_AVAILABLE"))
                .andExpect(jsonPath("$.code").value("ACCOUNTING_ITEM_NOT_AVAILABLE"))
                .andExpect(jsonPath("$.message").exists());
    }

    @Test
    void aRejectionKeepsTheThreeFieldsMotorCanRead() throws Exception {
        when(challengeReservationService.createChallengeReservation(any(), any(), any(), any(), anyBoolean(), any(), anyBoolean()))
                .thenThrow(new InsufficientLivesException(UUID.randomUUID(), 0));

        mvc.perform(asService(VALID_BODY))
                .andExpect(jsonPath("$.*", org.hamcrest.Matchers.hasSize(3)))
                .andExpect(jsonPath("$.reason").exists())
                .andExpect(jsonPath("$.code").exists())
                .andExpect(jsonPath("$.message").exists());
    }

    private static String withFilter(String itemFilter) {
        return """
                {"student_id": "stu-1", "challenge_id": "chl-1", "challenge_type": "NORMAL",
                 "content_type": "PRACTICAL", "life_at_stake": true, "item_filter": %s}
                """.formatted(itemFilter);
    }

    private static ChallengeReservationResponse sampleResponse() {
        return new ChallengeReservationResponse("lh-501", "stu-1", "course-1", "chl-1",
                List.of(new ReservedItem(UUID.randomUUID(), "ABSORB_FAILURE", null)));
    }

    private static MockHttpServletRequestBuilder postWith(String body) {
        return post(PATH).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static String bodyWithTypes(String challengeType, String contentType) {
        return """
                {"student_id": "stu-1", "challenge_id": "chl-1", "challenge_type": "%s",
                 "content_type": "%s", "life_at_stake": true}
                """.formatted(challengeType, contentType);
    }

    private static String bodyWith(String studentId, String challengeId) {
        return """
                {"student_id": "%s", "challenge_id": "%s", "challenge_type": "NORMAL",
                 "content_type": "PRACTICAL", "life_at_stake": true}
                """.formatted(studentId, challengeId);
    }

    private static MockHttpServletRequestBuilder asUser(String userId, String roles, String body) {
        return postWith(body).header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID).header("X-User-Id", userId)
                .header("X-User-Roles", roles);
    }

    private static MockHttpServletRequestBuilder asService(String body) {
        return postWith(body).header("X-Principal-Type", "service").header("X-Service-Id", "challenges-engine").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                .header("X-Service-Scopes", "MS,accounting.reservation.write");
    }
}
