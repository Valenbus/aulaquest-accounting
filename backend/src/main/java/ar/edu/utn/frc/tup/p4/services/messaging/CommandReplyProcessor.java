package ar.edu.utn.frc.tup.p4.services.messaging;

import ar.edu.utn.frc.tup.p4.exceptions.messaging.CommandRejectedException;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * Flujo comun de los comandos que contestan con una respuesta guardada: los
 * holds de monedas y equipar o desequipar items.
 *
 * <p>Intento: una transaccion con registerIfAbsent, el cambio de negocio, la
 * respuesta en el outbox y saveResultPayload. Un rechazo de negocio
 * (CommandRejectedException) revierte el intento entero, incluida la fila de
 * idempotencia, y una segunda transaccion, independiente, vuelve a registrar
 * el comando y escribe la respuesta de rechazo. Cualquier otra excepcion es
 * una falla tecnica: se propaga, el transporte reintenta y no se contesta.</p>
 *
 * <p>Un comando ya registrado nunca se vuelve a ejecutar: su respuesta
 * guardada se reenvia con el mismo eventId (OutboxEventPort.resend), porque
 * el receptor deduplica por eventId.</p>
 *
 * <p>Las dos transacciones las abre este procesador, asi que el llamador no
 * puede tener una abierta: dentro de una transaccion externa el rechazo no
 * seria independiente del intento fallido (se uniria a una transaccion ya
 * marcada para revertirse y el comando nunca se contestaria). Por eso falla
 * de entrada, antes de escribir nada. La plantilla usa la propagacion por
 * defecto a proposito: PROPAGATION_NEVER correria sin transaccion, y
 * REQUIRES_NEW esperaria los locks que tiene la transaccion suspendida.</p>
 *
 * <p>Las dos transacciones corren en READ COMMITTED (HU133): cada comando bloquea la
 * cuenta y despues lee, y en REPEATABLE READ veria la foto de antes de esperar el lock.</p>
 */
@Component
@Slf4j
@SuppressWarnings("PMD.CommentSize") // la javadoc de la clase documenta el contrato de transacciones
public class CommandReplyProcessor {

    /** Filas afectadas por una sentencia nativa de idempotencia que tuvo efecto. */
    private static final int ONE_ROW = 1;

    /** Campo que solo tiene una respuesta guardada con la forma de StoredCommandReply. */
    private static final String REPLY_SHAPE_FIELD = "aggregate_type";

    /** Abre cada una de las dos transacciones independientes. */
    private final TransactionTemplate transactions;

    /** Registro de idempotencia; se une a la transaccion de cada paso. */
    private final ProcessedEventRepository processedEvents;

    /** Escritor del outbox; se une a la transaccion de cada paso. */
    private final OutboxEventPort outbox;

    /** Serializa y lee la respuesta guardada. */
    private final ObjectMapper mapper;

    /**
     * Arma el procesador.
     * @param transactionManager abre cada una de las dos transacciones
     * @param processedEventRepository registro de idempotencia
     * @param outboxEventPort escritor del outbox
     * @param objectMapper serializa y lee la respuesta guardada
     */
    public CommandReplyProcessor(PlatformTransactionManager transactionManager,
                                 ProcessedEventRepository processedEventRepository,
                                 OutboxEventPort outboxEventPort, ObjectMapper objectMapper) {
        this.transactions = new TransactionTemplate(Objects.requireNonNull(transactionManager,
                "transactionManager"));
        // READ COMMITTED, como todo flujo que bloquea la cuenta y despues lee (regla del Sprint 3):
        // lockByKey y lockById hacen una lectura comun antes del FOR UPDATE, y en REPEATABLE READ
        // esa lectura fija la foto mientras se espera el lock. Los servicios se unen a esta
        // transaccion, asi que su propio aislamiento no cuenta: lo decide este template.
        this.transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.processedEvents = Objects.requireNonNull(processedEventRepository, "processedEvents");
        this.outbox = Objects.requireNonNull(outboxEventPort, "outbox");
        this.mapper = Objects.requireNonNull(objectMapper, "mapper");
    }

    /**
     * Procesa un comando bien formado. Vuelve normalmente si se aplico, se
     * rechazo o ya estaba contestado: recien ahi se puede confirmar el offset.
     * @param command datos del sobre con los que se registra
     * @param handling lo que ejecuta el dominio y como contesta
     * @return como termino
     * @throws IllegalTransactionStateException si el llamador tiene una transaccion abierta
     */
    public Outcome process(InboundCommand command, ReplyingCommand handling) {
        requireNoTransaction();
        try {
            return transactions.execute(status -> attempt(command, handling));
        } catch (CommandRejectedException rejection) {
            return answer(command, () -> handling.rejectionReply(rejection));
        }
    }

    /**
     * Contesta con un rechazo sin intentar nada, por ejemplo un comando con
     * datos mal formados que igual se puede registrar.
     * @param command datos del sobre con los que se registra
     * @param rejectionReply arma la respuesta de rechazo, dentro de su transaccion
     * @return REJECTED, o el resultado del reenvio si ya estaba contestado
     * @throws IllegalTransactionStateException si el llamador tiene una transaccion abierta
     */
    public Outcome reject(InboundCommand command, Supplier<OutboxMessage> rejectionReply) {
        requireNoTransaction();
        return answer(command, rejectionReply);
    }

    /**
     * Procesa un comando de forma sincronica.
     *
     * <p>Abre transacciones READ COMMITTED y registra la idempotencia en processed_events
     * igual que {@link #process(InboundCommand, ReplyingCommand)}, pero NO publica los
     * mensajes de respuesta en el outbox.</p>
     *
     * @param <T> tipo del resultado de dominio
     * @param command datos del sobre con los que se registra
     * @param handling lo que ejecuta el dominio y como contesta
     * @return resultado sincronico con el estado y la respuesta guardada
     * @throws IllegalTransactionStateException si el llamador tiene una transaccion abierta
     */
    public <T> SyncResult<T> processSync(InboundCommand command, SyncReplyingCommand<T> handling) {
        requireNoTransaction();
        try {
            return transactions.execute(status -> attemptSync(command, handling));
        } catch (CommandRejectedException rejection) {
            return answerSync(command, () -> handling.rejectionReply(rejection), handling);
        }
    }

    private Outcome attempt(InboundCommand command, ReplyingCommand handling) {
        if (!register(command)) {
            return resendSaved(command);
        }
        reply(command, handling.apply());
        return Outcome.APPLIED;
    }

    private <T> SyncResult<T> attemptSync(InboundCommand command, SyncReplyingCommand<T> handling) {
        if (!register(command)) {
            return readSavedSync(command, handling);
        }
        SyncReply<T> syncReply = handling.apply();
        StoredCommandReply stored = saveReplyPayloadOnly(command, syncReply.message());
        return SyncResult.applied(syncReply.result(), stored);
    }

    private Outcome answer(InboundCommand command, Supplier<OutboxMessage> rejectionReply) {
        return transactions.execute(status -> {
            if (!register(command)) {
                return resendSaved(command);
            }
            reply(command, rejectionReply.get());
            return Outcome.REJECTED;
        });
    }

    private <T> SyncResult<T> answerSync(InboundCommand command, Supplier<OutboxMessage> rejectionReply,
                                         SyncReplyingCommand<T> handling) {
        return transactions.execute(status -> {
            if (!register(command)) {
                return readSavedSync(command, handling);
            }
            StoredCommandReply stored = saveReplyPayloadOnly(command, rejectionReply.get());
            return SyncResult.rejected(stored);
        });
    }

    private boolean register(InboundCommand command) {
        return processedEvents.registerIfAbsent(command.eventId(), command.eventType(), command.producer())
                == ONE_ROW;
    }

    /**
     * Escribe la respuesta en el outbox y la guarda para las reentregas, en la
     * transaccion vigente.
     * @param command comando que se contesta
     * @param message respuesta a publicar
     */
    private void reply(InboundCommand command, OutboxMessage message) {
        Objects.requireNonNull(message, "reply");
        outbox.append(message);
        saveResultPayload(command, message);
    }

    private StoredCommandReply saveReplyPayloadOnly(InboundCommand command, OutboxMessage message) {
        Objects.requireNonNull(message, "reply");
        return saveResultPayload(command, message);
    }

    private StoredCommandReply saveResultPayload(InboundCommand command, OutboxMessage message) {
        StoredCommandReply savedReply = StoredCommandReply.of(message);
        String saved = json(savedReply);
        if (processedEvents.saveResultPayload(command.eventId(), saved) != ONE_ROW) {
            throw new IllegalStateException(describe(command) + " no estaba registrado");
        }
        return savedReply;
    }

    private StoredCommandReply readStoredReply(InboundCommand command) {
        String saved = processedEvents.findResultPayload(command.eventId()).orElseThrow(() ->
                new IllegalStateException(describe(command) + " esta registrado sin respuesta guardada"));
        StoredCommandReply reply;
        try {
            JsonNode savedNode = mapper.readTree(saved);
            if (!savedNode.hasNonNull(REPLY_SHAPE_FIELD)) {
                // Forma vieja, de antes de guardar la respuesta entera: no hay
                // nada que reenviar. Se lee como arbol para no depender de que
                // el mapper ignore campos desconocidos.
                log.warn("{} ya estaba procesado, pero su respuesta guardada tiene la forma vieja y no se "
                        + "reenvia", describe(command));
                return null;
            }
            reply = mapper.treeToValue(savedNode, StoredCommandReply.class);
        } catch (JsonProcessingException unreadable) {
            throw new IllegalStateException("La respuesta guardada de " + describe(command) + " no se puede leer",
                    unreadable);
        }
        if (!reply.hasAllFields()) {
            throw new IllegalStateException("La respuesta guardada de " + describe(command)
                    + " esta incompleta y no se puede reenviar");
        }
        return reply;
    }

    private Outcome resendSaved(InboundCommand command) {
        StoredCommandReply reply = readStoredReply(command);
        if (reply == null) {
            return Outcome.NOT_RESENT;
        }
        outbox.resend(reply.toMessage());
        return Outcome.RESENT;
    }

    private <T> SyncResult<T> readSavedSync(InboundCommand command, SyncReplyingCommand<T> handling) {
        StoredCommandReply reply = readStoredReply(command);
        if (reply == null) {
            throw new IllegalStateException(describe(command) + " tiene respuesta guardada con forma vieja");
        }
        if (!handling.isCompatibleReply(reply)) {
            return SyncResult.conflict(reply);
        }
        if (reply.eventType().endsWith("_REJECTED")) {
            return SyncResult.redeliveredRejection(reply);
        }
        return SyncResult.redeliveredSuccess(handling.deserializeSuccess(reply), reply);
    }

    private static void requireNoTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalTransactionStateException("CommandReplyProcessor abre sus propias transacciones "
                    + "y no se puede llamar dentro de una");
        }
    }

    private static String describe(InboundCommand command) {
        return "El comando " + command.eventType() + " " + command.eventId();
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("No se pudo serializar la respuesta del comando", failure);
        }
    }

    /** Como termino un comando. */
    public enum Outcome {

        /** Se ejecuto y se contesto con su respuesta. */
        APPLIED,

        /** Termino en un rechazo de negocio y se contesto con el rechazo. */
        REJECTED,

        /** Ya estaba contestado: se reenvio la respuesta guardada, con su eventId. */
        RESENT,

        /** Ya estaba contestado, pero la respuesta guardada tiene la forma vieja: no se reenvio nada. */
        NOT_RESENT,

        /**
         * El id ya estaba usado por otro pedido (otro cuerpo u otra operacion): no se reenvio
         * nada y no es una reentrega, es un rechazo del pedido nuevo.
         */
        CONFLICT;

        /**
         * Indica si el comando ya habia llegado antes.
         * @return true para RESENT y NOT_RESENT; CONFLICT no lo es: es otro pedido con el mismo id
         */
        public boolean isRedelivery() {
            return this == RESENT || this == NOT_RESENT;
        }
    }
}
