package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.controllers.accounts.AccountController;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountPublicDetail;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountStateResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.RankingAccountSummary;
import ar.edu.utn.frc.tup.p4.dtos.accounts.RankingAccountPage;
import ar.edu.utn.frc.tup.p4.dtos.accounts.RankingPageQuery;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotYetProvisionedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.exceptions.GlobalExceptionHandler;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountQueryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.util.List;

import static org.hamcrest.Matchers.hasSize;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class AccountControllerTest {
    private static final String BASE = "/api/accounting/courses/cohort-1/accounts";

    @Mock
    private AccountQueryService accounts;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new AccountController(accounts))
                .setControllerAdvice(new GlobalExceptionHandler())
                .addPlaceholderValue("app.api.private-path", "/api/accounting")
                .build();
    }

    @Test
    void meUsesOnlyAuthenticatedIdentityResolvedByTheService() throws Exception {
        when(accounts.getMyState("cohort-1")).thenReturn(state());
        mvc.perform(get(BASE + "/me").param("studentId", "someone-else"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available_balance").value(8.5))
                .andExpect(jsonPath("$.total_balance").value(10.5))
                .andExpect(jsonPath("$.reserved_balance").value(2))
                .andExpect(jsonPath("$.current_lives").value(3))
                .andExpect(jsonPath("$.max_lives").value(5))
                .andExpect(jsonPath("$.reserved_lives").value(1))
                .andExpect(jsonPath("$.total_lives_lost").value(4))
                .andExpect(jsonPath("$.is_active").value(true))
                .andExpect(jsonPath("$.availableBalance").doesNotExist());
        verify(accounts).getMyState("cohort-1");
    }

    @Test
    void missingLifeParametersAnswerServiceUnavailableWithoutAccountData() throws Exception {
        when(accounts.getMyState("cohort-1")).thenThrow(new LifeParametersUnavailableException());
        mvc.perform(get(BASE + "/me"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("LIFE_PARAMETERS_UNAVAILABLE"))
                .andExpect(jsonPath("$.total_balance").doesNotExist());
    }

    @Test
    void staffRoutePassesOnlyTheRequestedAccountKeyToTheService() throws Exception {
        AccountKey key = new AccountKey("student-1", "cohort-1");
        when(accounts.getStateForStaff(key)).thenReturn(state());
        mvc.perform(get(BASE + "/student-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_balance").value(10.5));
        verify(accounts).getStateForStaff(key);
    }

    @Test
    void privateBasePathCanBeConfigured() throws Exception {
        MockMvc customPathMvc = MockMvcBuilders.standaloneSetup(new AccountController(accounts))
                .setControllerAdvice(new GlobalExceptionHandler())
                .addPlaceholderValue("app.api.private-path", "/private/accounting")
                .build();
        when(accounts.getMyState("cohort-1")).thenReturn(state());
        customPathMvc.perform(get("/private/accounting/courses/cohort-1/accounts/me"))
                .andExpect(status().isOk());
    }

    @Test
    void rankingResponseContainsOnlyMinimalFieldsAndPaginationEnvelope() throws Exception {
        when(accounts.getRankingSummary("cohort-1", new RankingPageQuery(0, 500)))
                .thenReturn(new RankingAccountPage(List.of(new RankingAccountSummary("student-1", 0, true)),
                        0, 500, false));
        mvc.perform(get(BASE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].student_id").value("student-1"))
                .andExpect(jsonPath("$.content[0].total_lives_lost").value(0))
                .andExpect(jsonPath("$.content[0].never_lost_a_life").value(true))
                .andExpect(jsonPath("$.content[0].total_balance").doesNotExist())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(500))
                .andExpect(jsonPath("$.has_next").value(false));
    }

    @Test
    void authorizedEmptyRankingIsAnEmptyPage() throws Exception {
        when(accounts.getRankingSummary("cohort-1", new RankingPageQuery(1, 2)))
                .thenReturn(new RankingAccountPage(List.of(), 1, 2, false));
        mvc.perform(get(BASE).param("page", "1").param("size", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content", hasSize(0)))
                .andExpect(jsonPath("$.has_next").value(false));
    }

    @Test
    void invalidRankingPageIsRejected() throws Exception {
        mvc.perform(get(BASE).param("page", "-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_QUERY"))
                .andExpect(jsonPath("$.errors[0].field").value("page"))
                .andExpect(jsonPath("$.errors[0].code").value("VALIDATION_OUT_OF_RANGE"))
                .andExpect(jsonPath("$.errors[0].params.min").value(0));
        mvc.perform(get(BASE).param("size", "1001"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("size"))
                .andExpect(jsonPath("$.errors[0].code").value("VALIDATION_OUT_OF_RANGE"))
                .andExpect(jsonPath("$.errors[0].params.min").value(1))
                .andExpect(jsonPath("$.errors[0].params.max").value(1000));
        mvc.perform(get(BASE).param("size", "0"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(BASE).param("page", "-1").param("size", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors", hasSize(2)));
        verifyNoInteractions(accounts);
    }

    // B14: a page past any row is not an error, as in every paginated endpoint.
    @Test
    void aPagePastAnyRowReachesTheUseCaseAsAnEmptyPage() throws Exception {
        when(accounts.getRankingSummary("cohort-1", new RankingPageQuery(Integer.MAX_VALUE, 2)))
                .thenReturn(new RankingAccountPage(List.of(), Integer.MAX_VALUE, 2, false));

        mvc.perform(get(BASE).param("page", "2147483647").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(0)));
    }

    @Test
    void malformedRankingPageIsRejectedWithTheSharedFieldError() throws Exception {
        mvc.perform(get(BASE).param("page", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("page"))
                .andExpect(jsonPath("$.errors[0].code").value("VALIDATION_INVALID_FORMAT"));
        mvc.perform(get(BASE).param("size", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("size"));
        verifyNoInteractions(accounts);
    }

    @Test
    void thePublicDetailAnswersTheFourFieldsInSnakeCaseAndNoIdentifier() throws Exception {
        when(accounts.getPublicDetail(new AccountKey("student-1", "cohort-1")))
                .thenReturn(new AccountPublicDetail(new BigDecimal("850.00"), 2, 1, false));

        mvc.perform(get(BASE + "/student-1/public-detail"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_balance").value(850.00))
                .andExpect(jsonPath("$.current_lives").value(2))
                .andExpect(jsonPath("$.total_lives_lost").value(1))
                .andExpect(jsonPath("$.never_lost_a_life").value(false))
                // Una sola forma: la clave en camelCase no viaja.
                .andExpect(jsonPath("$.totalBalance").doesNotExist())
                // Sin identificadores: quien pregunta ya sabe de quien es la fila.
                .andExpect(jsonPath("$.studentId").doesNotExist())
                .andExpect(jsonPath("$.student_id").doesNotExist());
    }

    @Test
    void aMissingOrInactiveAccountHasNoPublicDetail() throws Exception {
        when(accounts.getPublicDetail(new AccountKey("student-1", "cohort-1")))
                .thenThrow(new AccountNotFoundException("student-1", "cohort-1"));

        mvc.perform(get(BASE + "/student-1/public-detail"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("ACCOUNT_NOT_FOUND"));
    }

    @Test
    void missingAccountMapsToNotFoundWithoutInventingProvisioningState() throws Exception {
        when(accounts.getMyState("cohort-1"))
                .thenThrow(new AccountNotFoundException("student-1", "cohort-1"));
        mvc.perform(get(BASE + "/me"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("ACCOUNT_NOT_FOUND"));
    }

    @Test
    void enrolledStudentAwaitingAccountGetsDistinctNotFoundCode() throws Exception {
        when(accounts.getMyState("cohort-1")).thenThrow(new AccountNotYetProvisionedException());
        mvc.perform(get(BASE + "/me"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("ACCOUNT_NOT_YET_PROVISIONED"))
                .andExpect(jsonPath("$.total_balance").doesNotExist());
    }

    @Test
    void inactiveOwnAccountReturnsCanonicalConflictWithoutAccountData() throws Exception {
        when(accounts.getMyState("cohort-1")).thenThrow(new AccountInactiveException());
        mvc.perform(get(BASE + "/me"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("ACCOUNT_INACTIVE"))
                .andExpect(jsonPath("$.code").value("ACCOUNTING_ACCOUNT_INACTIVE"))
                .andExpect(jsonPath("$.total_balance").doesNotExist());
    }

    @Test
    void authorizationFailuresHaveDistinctStatusesAndNeverReturnAccountData() throws Exception {
        assertDenied(AccountAccessDeniedException.Reason.UNAUTHENTICATED, 401, "UNAUTHENTICATED");
        assertDenied(AccountAccessDeniedException.Reason.FORBIDDEN, 403, "ACCESS_FORBIDDEN");
        assertDenied(AccountAccessDeniedException.Reason.DEPENDENCY_UNAVAILABLE, 503, "DEPENDENCY_UNAVAILABLE");
        assertDenied(AccountAccessDeniedException.Reason.POLICY_UNAVAILABLE, 503, "POLICY_UNAVAILABLE");
    }

    @Test
    void noAccountMutationEndpointIsExposed() throws Exception {
        mvc.perform(post(BASE + "/student-1"))
                .andExpect(status().isMethodNotAllowed());
        verifyNoInteractions(accounts);
    }

    private void assertDenied(AccountAccessDeniedException.Reason reason, int statusCode, String errorCode)
            throws Exception {
        doThrow(new AccountAccessDeniedException(reason)).when(accounts).getMyState("cohort-1");
        mvc.perform(get(BASE + "/me"))
                .andExpect(status().is(statusCode))
                .andExpect(jsonPath("$.error").value(errorCode))
                .andExpect(jsonPath("$.total_balance").doesNotExist());
    }

    private AccountStateResponse state() {
        return new AccountStateResponse(new BigDecimal("8.50"), new BigDecimal("10.50"),
                new BigDecimal("2.00"), 3, 5, 1, 4, true);
    }
}
