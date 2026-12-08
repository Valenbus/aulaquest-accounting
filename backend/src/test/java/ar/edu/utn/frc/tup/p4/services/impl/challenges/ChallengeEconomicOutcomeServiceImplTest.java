package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AccountNow;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptEffect;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeEconomicOutcomeResponse;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeSettlementStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.CoinsEffect;
import ar.edu.utn.frc.tup.p4.dtos.challenges.EffectStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ItemsEffect;
import ar.edu.utn.frc.tup.p4.dtos.challenges.LivesEffect;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Unit tests of {@link ChallengeEconomicOutcomeServiceImpl}: PAR-12 outside a tx. */
class ChallengeEconomicOutcomeServiceImplTest {

    private static final AccountKey KEY = new AccountKey("stu-1", "crs-1");
    private static final String ATTEMPT = "att-1";

    private final ChallengeEconomicOutcomeReader reader = mock(ChallengeEconomicOutcomeReader.class);
    private final LifeParametersProvider lifeParameters = mock(LifeParametersProvider.class);
    private final ChallengeEconomicOutcomeServiceImpl service =
            new ChallengeEconomicOutcomeServiceImpl(reader, lifeParameters);

    @Test
    @DisplayName("it adds the PAR-12 maximum after the read and keeps the rest")
    void addsMaxLivesAfterTheRead() {
        when(reader.read(KEY, ATTEMPT)).thenReturn(response());
        when(lifeParameters.forCohort("crs-1")).thenReturn(new LifeParameters(1L, 3, 5));

        ChallengeEconomicOutcomeResponse result = service.getAttemptEconomicOutcome(KEY, ATTEMPT);

        assertEquals(5, result.accountNow().maxLives());
        assertEquals(2, result.accountNow().currentLives());
        assertEquals(EffectStatus.CONFIRMED, result.attemptEffect().coins().status());
        InOrder order = inOrder(reader, lifeParameters);
        order.verify(reader).read(KEY, ATTEMPT);
        order.verify(lifeParameters).forCohort("crs-1");
    }

    @Test
    @DisplayName("Courses down gives max_lives null and the rest of the effect intact")
    void coursesDownKeepsTheEffect() {
        when(reader.read(KEY, ATTEMPT)).thenReturn(response());
        when(lifeParameters.forCohort(anyString())).thenThrow(new LifeParametersUnavailableException());

        ChallengeEconomicOutcomeResponse result = service.getAttemptEconomicOutcome(KEY, ATTEMPT);

        assertNull(result.accountNow().maxLives());
        assertEquals(new BigDecimal("12.50"), result.attemptEffect().coins().netAmount());
        assertEquals(ChallengeLifeSettlementStatus.SETTLED, result.settlementStatus());
    }

    @Test
    @DisplayName("a missing account answers not found without asking Courses")
    void missingAccountDoesNotCallCourses() {
        when(reader.read(KEY, ATTEMPT)).thenThrow(new AccountNotFoundException("stu-1", "crs-1"));

        assertThrows(AccountNotFoundException.class, () -> service.getAttemptEconomicOutcome(KEY, ATTEMPT));
        verifyNoInteractions(lifeParameters);
    }

    @Test
    @DisplayName("Courses is called with no transaction open, and the method opens none")
    void coursesIsCalledOutsideAnyTransaction() throws NoSuchMethodException {
        AtomicBoolean active = new AtomicBoolean(true);
        when(reader.read(KEY, ATTEMPT)).thenReturn(response());
        when(lifeParameters.forCohort("crs-1")).thenAnswer(invocation -> {
            active.set(TransactionSynchronizationManager.isActualTransactionActive());
            return new LifeParameters(1L, 3, 5);
        });

        service.getAttemptEconomicOutcome(KEY, ATTEMPT);

        assertFalse(active.get());
        Transactional marker = ChallengeEconomicOutcomeServiceImpl.class
                .getMethod("getAttemptEconomicOutcome", AccountKey.class, String.class)
                .getAnnotation(Transactional.class);
        assertTrue(marker != null && marker.propagation() == Propagation.NOT_SUPPORTED);
    }

    private static ChallengeEconomicOutcomeResponse response() {
        return new ChallengeEconomicOutcomeResponse("stu-1", "crs-1", ATTEMPT,
                ChallengeLifeSettlementStatus.SETTLED, null, false, 1, 0, "e1", "e1",
                new AttemptEffect(LivesEffect.without(EffectStatus.UNKNOWN),
                        new CoinsEffect(EffectStatus.CONFIRMED, new BigDecimal("12.50")),
                        new ItemsEffect(EffectStatus.CONFIRMED, java.util.List.of())),
                new AccountNow(Instant.parse("2026-11-12T20:00:00Z"), 2, 0, null, new BigDecimal("120.00")));
    }
}
