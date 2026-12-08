package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.impl.lives.LivesLedgerWriteServiceImpl;
import ar.edu.utn.frc.tup.p4.services.lives.LivesMetrics;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * El cable exacto de LIFE_CREDITED y LIFE_DEBITED, como queda en la fila del
 * outbox que el relay manda a accounting.events tal cual (issue #227,
 * contratos-kafka v8): todo en snake_case, con el mapper comun. Lo consume
 * Roadmap, que con estos eventos proyecta recovery_pending en la matricula, asi
 * que un cambio de nombre o un campo de mas rompe a otro equipo y tiene que verse aca.
 * KafkaSnakeCaseWireTest controla todos los records; este fija el JSON de estos dos.
 * never_lost_a_life lo pidio Notificaciones (#284) y sale de totalLivesLost.
 */
class LivesLedgerEventsWireTest {

    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000000088");
    private static final String STUDENT = "6f1c2a4e-0b7d-4c3e-9a51-2d8e7f4b1c90";
    private static final String COURSE = "c0a8012e-3f4b-4d5c-8e6f-7a8b9c0d1e2f";
    private static final String CHALLENGE = "a1b2c3d4-e5f6-4a7b-8c9d-0e1f2a3b4c5d";
    private static final String ORDER = "9e8d7c6b-5a49-4382-9716-05f4e3d2c1b0";

    private final OutboxEventPort outbox = mock(OutboxEventPort.class);
    private final AccountAccessService accounts = mock(AccountAccessService.class);
    private final StudentAccount account = mock(StudentAccount.class);
    private final LivesLedgerWriteServiceImpl writer = new LivesLedgerWriteServiceImpl(
            mock(LivesLedgerRepository.class), mock(LivesMetrics.class), accounts, outbox,
            new MappersConfig().objectMapper());

    @BeforeEach
    void setUp() {
        when(account.getKey()).thenReturn(new AccountKey(STUDENT, COURSE));
        when(accounts.findById(ACCOUNT)).thenReturn(account);
    }

    private OutboxMessage published() {
        ArgumentCaptor<OutboxMessage> message = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outbox).append(message.capture());
        return message.getValue();
    }

    @Test
    @DisplayName("LIFE_CREDITED de una compra sale en snake_case, con el delta aplicado y sin campos de mas")
    void lifeCreditedIsSnakeCase() {
        writer.recordCreditEntry(ACCOUNT, 2, 3, LifeMovementType.LIFE_PURCHASE_CREDIT, ORDER,
                SystemActor.SYSTEM_USER_ID);

        OutboxMessage message = published();
        assertEquals("LIFE_CREDITED", message.getEventType());
        assertEquals(STUDENT + ":" + COURSE, message.getPartitionKey());
        assertEquals("{\"student_id\":\"" + STUDENT + "\",\"course_id\":\"" + COURSE + "\","
                + "\"lives_awarded\":2,\"current_lives\":3,\"movement_type\":\"LIFE_PURCHASE_CREDIT\","
                + "\"source_reference_id\":\"" + ORDER + "\",\"never_lost_a_life\":true}",
                message.getPayload());
    }

    @Test
    @DisplayName("LIFE_CREDITED de una recuperacion acredita una vida, referencia el intento y ya perdio vidas")
    void recoveryCreditIsSnakeCase() {
        when(account.getTotalLivesLost()).thenReturn(2);

        writer.recordCreditEntry(ACCOUNT, 1, 2, LifeMovementType.CHALLENGE_RECOVERY_CREDIT, CHALLENGE,
                SystemActor.SYSTEM_USER_ID);

        assertEquals("{\"student_id\":\"" + STUDENT + "\",\"course_id\":\"" + COURSE + "\","
                + "\"lives_awarded\":1,\"current_lives\":2,\"movement_type\":\"CHALLENGE_RECOVERY_CREDIT\","
                + "\"source_reference_id\":\"" + CHALLENGE + "\",\"never_lost_a_life\":false}",
                published().getPayload());
    }

    @Test
    @DisplayName("LIFE_DEBITED sale en snake_case, con quantity sin signo y never_lost_a_life en false")
    void lifeDebitedIsSnakeCase() {
        // El llamador suma totalLivesLost antes del asiento, en la misma transaccion.
        when(account.getTotalLivesLost()).thenReturn(1);

        writer.recordChallengeDeduct(ACCOUNT, 1, CHALLENGE, SystemActor.SYSTEM_USER_ID);

        OutboxMessage message = published();
        assertEquals("LIFE_DEBITED", message.getEventType());
        assertEquals(STUDENT + ":" + COURSE, message.getPartitionKey());
        assertEquals("{\"student_id\":\"" + STUDENT + "\",\"course_id\":\"" + COURSE + "\","
                + "\"quantity\":1,\"current_lives\":1,\"movement_type\":\"CHALLENGE_DEDUCT\","
                + "\"source_reference_id\":\"" + CHALLENGE + "\",\"never_lost_a_life\":false}",
                message.getPayload());
    }

    @Test
    @DisplayName("LIFE_MOVEMENT_REVERSED sale en snake_case, con quantity con signo, el asiento revertido y sin el motivo")
    void lifeMovementReversedIsSnakeCase() {
        LivesLedgerEntryEntity loss = LivesLedgerEntryEntity.challengeDeduct(ACCOUNT, 1, CHALLENGE, null,
                SystemActor.SYSTEM_USER_ID);
        UUID admin = UUID.fromString("7c9e6679-7425-40de-944b-e07fc1f90ae7");

        writer.recordReversal(loss, 1, 2, admin, ActorRole.ADMIN, "Apelacion aceptada");

        OutboxMessage message = published();
        assertEquals("LIFE_MOVEMENT_REVERSED", message.getEventType());
        assertEquals(STUDENT + ":" + COURSE, message.getPartitionKey());
        assertEquals("{\"student_id\":\"" + STUDENT + "\",\"course_id\":\"" + COURSE + "\","
                + "\"quantity\":1,\"current_lives\":2,\"movement_type\":\"LIFE_REVERSAL\","
                + "\"source_reference_id\":\"" + CHALLENGE + "\",\"never_lost_a_life\":true,"
                + "\"reversion_of_id\":\"" + loss.getId() + "\"}",
                message.getPayload());
        assertFalse(message.getPayload().contains("Apelacion"), "the ADMIN reason is never published");
    }
}
