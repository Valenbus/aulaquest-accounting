package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Mecánica común de los cierres de Motor: las dos transacciones a mano, la
 * idempotencia y el bloqueo de la cuenta. Lo usan los cuatro flujos
 * (liquidar, anular, revertir y rectificar), que no repiten nada de esto.
 * <p>No lleva {@code @Transactional}: el {@code try/catch} de
 * {@link #rejectingWithCause} tiene que quedar afuera de la transacción del
 * intento, para que se revierta antes de publicar el rechazo.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.challenges.resolver.enabled", havingValue = "true", matchIfMissing = false)
@SuppressWarnings("PMD.CommentSize")
public final class ChallengeClosureTransactions {

    /** Motivo del rechazo de un payload con campos de Motor faltantes o mal formados. */
    static final String INVALID_PAYLOAD_REASON = "INVALID_PAYLOAD";

    /** Motivo del rechazo de un cierre que agotó los reintentos por una falla técnica. */
    static final String TECHNICAL_FAILURE_REASON = "TECHNICAL_FAILURE";

    /** Registro de idempotencia; una sola vez acá, nunca en los colaboradores. */
    private final ProcessedEventRepository idempotencyPort;

    /** Bloqueo de cuenta; resuelve el accountId que reciben los demás colaboradores. */
    private final AccountAccessService accountAccessService;

    /** Administrador de transacciones de Spring, para demarcar las dos transacciones a mano. */
    private final PlatformTransactionManager transactionManager;

    /**
     * Template de la transacción del intento: {@code REQUIRED} y {@code READ COMMITTED}.
     * {@code lockByKey} lee la cuenta antes del {@code FOR UPDATE} y en REPEATABLE READ
     * esa lectura fija la foto. Si el listener corriera dentro de una transacción, el
     * template se uniría a ella y el aislamiento no se aplicaría.
     * @return template nuevo, uno por llamada
     */
    private TransactionTemplate attemptTransaction() {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return template;
    }

    /**
     * Corre el intento y, si falla por un motivo de negocio, publica el rechazo en otra
     * transacción. Es el único lugar de los flujos que atrapa excepciones: una que
     * {@code reasonOf} no sabe traducir es un fallo técnico y se vuelve a lanzar.
     * @param attempt transacción del intento
     * @param reasonOf traduce la excepción al motivo del rechazo, o {@code null} si no es de negocio
     * @param reject publica el rechazo con el motivo y la excepción que lo causó
     */
    void rejectingWithCause(Runnable attempt, Function<RuntimeException, String> reasonOf,
                            BiConsumer<String, RuntimeException> reject) {
        try {
            attempt.run();
        } catch (RuntimeException e) {
            String reason = reasonOf.apply(e);
            if (reason == null) {
                throw e;
            }
            reject.accept(reason, e);
        }
    }

    // El caso común: el rechazo solo necesita el motivo.
    void rejectingBusinessFailures(Runnable attempt, Function<RuntimeException, String> reasonOf,
                                   Consumer<String> reject) {
        rejectingWithCause(attempt, reasonOf, (reason, cause) -> reject.accept(reason));
    }

    // Transacción del intento: un evento ya registrado no se vuelve a procesar.
    void runOnce(String eventId, ClosureEventType eventType, String producer, Runnable body) {
        registeringOnce(attemptTransaction(), eventId, eventType, producer, body);
    }

    // Otra transacción, porque la del intento ya se revirtió. Un evento ya
    // registrado no vuelve a publicarse.
    void publishInNewTransaction(String eventId, ClosureEventType eventType, String producer,
                                 Runnable publish) {
        TransactionTemplate requiresNew = new TransactionTemplate(transactionManager);
        requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        registeringOnce(requiresNew, eventId, eventType, producer, publish);
    }

    // Otra transacción, sin registrar el eventId: Motor reenvía el mismo cierre con ese
    // mismo id después de una falla técnica, y registrarlo haría descartar el reenvío.
    void publishWithoutRegistering(Runnable publish) {
        TransactionTemplate requiresNew = new TransactionTemplate(transactionManager);
        requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        requiresNew.executeWithoutResult(txStatus -> publish.run());
    }

    // Registra el evento y corre el cuerpo solo la primera vez, en la transacción dada.
    private void registeringOnce(TransactionTemplate transaction, String eventId, ClosureEventType eventType,
                                 String producer, Runnable body) {
        transaction.executeWithoutResult(txStatus -> {
            if (idempotencyPort.registerIfAbsent(eventId, eventType.name(), producer) == 0) {
                return;
            }
            body.run();
        });
    }

    /**
     * Bloquea la cuenta por (studentId, courseId), exige que esté activa y devuelve su
     * accountId ya resuelto. La validación va acá, apenas después del lock y antes de
     * llamar a ningún colaborador, porque algunas ramas (recuperación desaprobada,
     * anulación) no tienen otro colaborador que la haga. El lock es un
     * {@code SELECT ... FOR UPDATE} que lee lo último confirmado: si una baja ganó el
     * lock, acá ya se ve la cuenta inactiva.
     * @param studentId alumno dueño de la cuenta
     * @param courseId curso al que pertenece la cuenta
     * @return el accountId de la cuenta ya bloqueada
     */
    UUID lockAccount(String studentId, String courseId) {
        StudentAccount account = accountAccessService.lockByKey(new AccountKey(studentId, courseId));
        account.requireActive();
        return account.getAccountId();
    }
}
