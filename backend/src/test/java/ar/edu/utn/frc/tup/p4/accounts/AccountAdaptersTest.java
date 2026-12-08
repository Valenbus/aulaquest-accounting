package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.EventStreamCurrentEnrollment;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.ProcessedEventClaimAdapter;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.SecurityContextAccountIdentityProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Small account adapters whose only branches are not reached by the use-case tests. */
class AccountAdaptersTest {

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void claimIsTrueOnlyWhenTheIdempotencyRowWasInserted() {
        ProcessedEventRepository processedEvents = mock(ProcessedEventRepository.class);
        when(processedEvents.registerIfAbsent("new", "STUDENT_ENROLLED", "courses")).thenReturn(1);
        when(processedEvents.registerIfAbsent("seen", "STUDENT_ENROLLED", "courses")).thenReturn(0);
        ProcessedEventClaimAdapter claims = new ProcessedEventClaimAdapter(processedEvents);

        assertThat(claims.claim("new", "STUDENT_ENROLLED", "courses")).isTrue();
        assertThat(claims.claim("seen", "STUDENT_ENROLLED", "courses")).isFalse();
    }

    @Test
    void currentEnrollmentTrustsTheEvent() {
        assertThatCode(() -> new EventStreamCurrentEnrollment()
                .requireCurrent(new AccountKey("student", "cohort"), "enrollment")).doesNotThrowAnyException();
    }

    @Test
    void identityWithoutAuthenticationIsUnauthenticated() {
        assertUnauthenticated();
    }

    @Test
    void identityNotAuthenticatedIsUnauthenticated() {
        TestingAuthenticationToken token = new TestingAuthenticationToken("subject", null);
        token.setAuthenticated(false);
        SecurityContextHolder.getContext().setAuthentication(token);

        assertUnauthenticated();
    }

    @Test
    void identityWhosePrincipalIsNotTextIsUnauthenticated() {
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken(List.of("subject"), null, "ROLE_STUDENT"));

        assertUnauthenticated();
    }

    private static void assertUnauthenticated() {
        assertThatThrownBy(() -> new SecurityContextAccountIdentityProvider().currentActor())
                .isInstanceOfSatisfying(AccountAccessDeniedException.class, exception ->
                        assertThat(exception.getReason()).isEqualTo(AccountAccessDeniedException.Reason.UNAUTHENTICATED));
    }
}
