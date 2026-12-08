package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeClosureType;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeSettlementEntity;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadyAbortedException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadySettledException;
import ar.edu.utn.frc.tup.p4.repositories.challenges.ChallengeSettlementRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The registry of closures: the first closure of an attempt is inserted, and a second one is rejected
 * according to how the first one ended, never according to the one that comes now.
 */
class ChallengeSettlementServiceImplTest {

    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final String ATTEMPT = "att-1";
    private static final String EVENT = "evt-1";

    private final ChallengeSettlementRepository repository = mock(ChallengeSettlementRepository.class);
    private final ChallengeSettlementServiceImpl service = new ChallengeSettlementServiceImpl(repository);

    @Test
    void theFirstCompletedClosureIsInsertedWithItsTypeAndVerdict() {
        when(repository.registerIfAbsent(any())).thenReturn(1);

        service.registerCompleted(ACCOUNT, ATTEMPT, ChallengeType.LLM, AttemptStatus.DISAPPROVE, EVENT);

        ChallengeSettlementEntity row = inserted();
        assertThat(row.getId()).isNotNull();
        assertThat(row.getAccountId()).isEqualTo(ACCOUNT);
        assertThat(row.getChallengeId()).isEqualTo(ATTEMPT);
        assertThat(row.getClosureType()).isEqualTo(ChallengeClosureType.COMPLETED);
        assertThat(row.getChallengeType()).isEqualTo(ChallengeType.LLM);
        assertThat(row.getVerdict()).isEqualTo(AttemptStatus.DISAPPROVE);
        assertThat(row.getEventId()).isEqualTo(EVENT);
        verify(repository, never()).lockClosureType(any(), any());
    }

    @Test
    void theFirstAbortIsInsertedWithoutTypeNorVerdict() {
        when(repository.registerIfAbsent(any())).thenReturn(1);

        service.registerAborted(ACCOUNT, ATTEMPT, EVENT);

        ChallengeSettlementEntity row = inserted();
        assertThat(row.getClosureType()).isEqualTo(ChallengeClosureType.ABORTED);
        assertThat(row.getChallengeType()).isNull();
        assertThat(row.getVerdict()).isNull();
        assertThat(row.getEventId()).isEqualTo(EVENT);
        verify(repository, never()).lockClosureType(any(), any());
    }

    @Test
    void aSecondClosureOfASettledAttemptIsRejectedAsAlreadySettled() {
        firstClosureWas(ChallengeClosureType.COMPLETED);

        assertThatThrownBy(() -> service.registerCompleted(ACCOUNT, ATTEMPT, ChallengeType.NORMAL,
                AttemptStatus.APPROVED, EVENT)).isInstanceOf(AttemptAlreadySettledException.class);
        assertThatThrownBy(() -> service.registerAborted(ACCOUNT, ATTEMPT, EVENT))
                .isInstanceOf(AttemptAlreadySettledException.class);
    }

    @Test
    void aSecondClosureOfAnAbortedAttemptIsRejectedAsAlreadyAborted() {
        firstClosureWas(ChallengeClosureType.ABORTED);

        assertThatThrownBy(() -> service.registerCompleted(ACCOUNT, ATTEMPT, ChallengeType.LIVES,
                AttemptStatus.APPROVED, EVENT)).isInstanceOf(AttemptAlreadyAbortedException.class);
        assertThatThrownBy(() -> service.registerAborted(ACCOUNT, ATTEMPT, EVENT))
                .isInstanceOf(AttemptAlreadyAbortedException.class);
    }

    @Test
    void aDuplicateWhoseRowCannotBeReadIsATechnicalFailure() {
        when(repository.registerIfAbsent(any())).thenReturn(0);
        when(repository.lockClosureType(ACCOUNT, ATTEMPT)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.registerAborted(ACCOUNT, ATTEMPT, EVENT))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void requireNotClosedDoesNothingWhenTheAttemptHasNoClosure() {
        when(repository.lockClosureType(ACCOUNT, ATTEMPT)).thenReturn(Optional.empty());

        assertThatCode(() -> service.requireNotClosed(ACCOUNT, ATTEMPT)).doesNotThrowAnyException();

        verify(repository, never()).registerIfAbsent(any());
    }

    @Test
    void requireNotClosedRejectsAnAttemptThatWasSettled() {
        when(repository.lockClosureType(ACCOUNT, ATTEMPT)).thenReturn(Optional.of(ChallengeClosureType.COMPLETED));

        assertThatThrownBy(() -> service.requireNotClosed(ACCOUNT, ATTEMPT))
                .isInstanceOf(AttemptAlreadySettledException.class);

        verify(repository, never()).registerIfAbsent(any());
    }

    @Test
    void requireNotClosedRejectsAnAttemptThatWasAborted() {
        when(repository.lockClosureType(ACCOUNT, ATTEMPT)).thenReturn(Optional.of(ChallengeClosureType.ABORTED));

        assertThatThrownBy(() -> service.requireNotClosed(ACCOUNT, ATTEMPT))
                .isInstanceOf(AttemptAlreadyAbortedException.class);

        verify(repository, never()).registerIfAbsent(any());
    }

    private void firstClosureWas(ChallengeClosureType type) {
        when(repository.registerIfAbsent(any())).thenReturn(0);
        when(repository.lockClosureType(ACCOUNT, ATTEMPT)).thenReturn(Optional.of(type));
    }

    private ChallengeSettlementEntity inserted() {
        ArgumentCaptor<ChallengeSettlementEntity> row = ArgumentCaptor.forClass(ChallengeSettlementEntity.class);
        verify(repository).registerIfAbsent(row.capture());
        return row.getValue();
    }
}
