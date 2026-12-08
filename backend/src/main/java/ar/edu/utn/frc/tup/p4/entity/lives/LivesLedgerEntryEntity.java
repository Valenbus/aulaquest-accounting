package ar.edu.utn.frc.tup.p4.entity.lives;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.exceptions.lives.InvalidLivesLedgerEntryException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Asiento del ledger de vidas (tabla lives_ledgers).
 *
 * <p>Append-only: se crea solo con las fabricas de cada tipo de movimiento, no
 * tiene setters y es @Immutable, asi que Hibernate nunca emite un UPDATE sobre una
 * fila ya insertada; el repositorio no expone update ni delete. Igual que en
 * coins_ledgers, ademas la base rechaza todo UPDATE y DELETE con triggers
 * (V20261117184244__ledgers_db_immutability.sql).</p>
 *
 * <p>Las fechas son hora de la JVM: con la sesion MySQL en UTC, Hibernate las
 * convierte al instante correcto al guardar y al leer.</p>
 *
 * <p>quantity es siempre el cambio efectivo de currentLives, no lo pedido: una
 * compra al maximo se registra con cero. Una reversion (LIFE_REVERSAL) es el
 * asiento compensatorio del original, truncado en el maximo: apunta a el con reversion_of_id
 * y guarda quien la pidio; en el resto de los asientos esas columnas van en NULL
 * (chk_lives_ledgers_reversal_actor).</p>
 */
@Entity
@Immutable
@SuppressWarnings("PMD.CommentSize") // Checkstyle exige @param por parametro: el javadoc supera 6 lineas
@Table(name = "lives_ledgers")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class LivesLedgerEntryEntity {

    /** Longitud de los identificadores guardados como CHAR(36). */
    private static final int IDENTIFIER_LENGTH = 36;

    /** Longitud maxima de la descripcion. */
    private static final int DESCRIPTION_LENGTH = 100;

    /** Inicio de los mensajes de validacion por campo. */
    private static final String FIELD_PREFIX = "The ";

    /** Cantidad fija de un debito por desafio desaprobado. */
    private static final int CHALLENGE_DEDUCT_QUANTITY = -1;

    /** Cantidad fija de un credito por desafio de recuperacion. */
    private static final int RECOVERY_CREDIT_QUANTITY = 1;

    /** Largo de la columna performed_by_actor_role. */
    private static final int ROLE_LENGTH = 16;

    /** Primera revision de una rectificacion. */
    private static final int FIRST_RESULT_REVISION = 1;

    /** Identificador propio del asiento, generado una sola vez. */
    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private UUID id;

    /** Cuenta duena del movimiento (FK a student_accounts.id). */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "account_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private UUID accountId;

    /** Cambio efectivo de vidas: positivo en creditos, negativo en debitos. */
    @Column(name = "quantity", nullable = false, updatable = false)
    private int quantity;

    /** currentLives de la cuenta inmediatamente despues del asiento. */
    @Column(name = "lives_after", nullable = false, updatable = false)
    private int livesAfter;

    /** Tipo de movimiento: fija el signo y el evento contable. */
    @Enumerated(EnumType.STRING)
    @Column(name = "movement_type", nullable = false, updatable = false)
    private LifeMovementType movementType;

    /** Referencia de negocio: matricula, challengeId u orderId. */
    @Column(name = "source_reference_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String sourceReferenceId;

    /** Asiento original cuando esta fila es una reversion; null en el resto. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "reversion_of_id", updatable = false, length = IDENTIFIER_LENGTH)
    private UUID reversionOfId;

    /** Quien pidio la reversion; solo en LIFE_REVERSAL. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "performed_by_actor_id", updatable = false, length = IDENTIFIER_LENGTH)
    private UUID performedByActorId;

    /** Rol con el que se pidio la reversion; solo en LIFE_REVERSAL. */
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "performed_by_actor_role", updatable = false, length = ROLE_LENGTH)
    private ActorRole performedByActorRole;

    /** Nota opcional del movimiento; en una reversion, el motivo obligatorio. */
    @Column(name = "description", updatable = false, length = DESCRIPTION_LENGTH)
    private String description;

    /**
     * Revision de la rectificacion a la que pertenece un ajuste (tpi-accounting#456): separa las
     * rectificaciones de un mismo intento. Nula en todo otro movimiento y en los ajustes
     * escritos antes de que existiera la columna.
     */
    @Column(name = "result_revision", updatable = false)
    private Integer resultRevision;

    /** Instante de registro, fijado por la fabrica (hora de la JVM). */
    @Column(name = "created_datetime", nullable = false, updatable = false)
    private LocalDateTime createdDatetime;

    /** Actor o proceso que registro el asiento. */
    @Column(name = "created_user", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String createdUser;

    /** Igual a createdDatetime: un asiento nunca se actualiza. */
    @Column(name = "last_updated_datetime", nullable = false, updatable = false)
    private LocalDateTime lastUpdatedDatetime;

    /** Igual a createdUser: un asiento nunca se actualiza. */
    @Column(name = "last_updated_user", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String lastUpdatedUser;

    /** Siempre true: la baja logica nunca se usa para ocultar historia. */
    @Column(name = "is_active", nullable = false, updatable = false)
    private Boolean isActive;

    /**
     * Asiento inicial de una cuenta nueva, que parte de cero vidas.
     * @param accountId cuenta recien creada
     * @param initialLives valor inicial de PAR-12; cero es valido
     * @param enrollmentReference referencia de matricula acordada con Persona 1
     * @param createdUser actor o proceso que abre la cuenta
     * @return asiento INITIAL_CREDIT con quantity = livesAfter = initialLives
     */
    public static LivesLedgerEntryEntity initialCredit(UUID accountId, int initialLives,
                                                       String enrollmentReference, String createdUser) {
        requireNonNegative(initialLives, "initial lives");
        return create(accountId, LifeMovementType.INITIAL_CREDIT, initialLives, initialLives,
                enrollmentReference, null, createdUser);
    }

    /**
     * Credito por compra confirmada de vidas.
     * @param accountId cuenta acreditada
     * @param appliedDelta vidas efectivamente acreditadas; cero si la cuenta ya estaba al maximo
     * @param livesAfter currentLives resultante
     * @param orderId orden de Mercado
     * @param createdUser actor o proceso que registra el credito
     * @return asiento LIFE_PURCHASE_CREDIT
     */
    public static LivesLedgerEntryEntity purchaseCredit(UUID accountId, int appliedDelta, int livesAfter,
                                                        String orderId, String createdUser) {
        requireNonNegative(appliedDelta, "purchase delta");
        if (livesAfter < appliedDelta) {
            throw new InvalidLivesLedgerEntryException(
                    "Lives after a purchase cannot be lower than the credited delta");
        }
        return create(accountId, LifeMovementType.LIFE_PURCHASE_CREDIT, appliedDelta, livesAfter,
                orderId, null, createdUser);
    }

    /**
     * Credito por desafio de recuperacion aprobado: siempre una vida. Quien llama
     * ya valido currentLives = 0 y el maximo de PAR-12, y ya aplico el credito.
     * @param accountId cuenta acreditada
     * @param livesAfter currentLives resultante; al menos 1
     * @param challengeId desafio de recuperacion que origino el credito
     * @param createdUser actor o proceso que registra el credito
     * @return asiento CHALLENGE_RECOVERY_CREDIT con quantity = +1
     */
    public static LivesLedgerEntryEntity recoveryCredit(UUID accountId, int livesAfter, String challengeId,
                                                        String createdUser) {
        if (livesAfter < RECOVERY_CREDIT_QUANTITY) {
            throw new InvalidLivesLedgerEntryException(
                    "Lives after a recovery credit cannot be lower than the credited life");
        }
        return create(accountId, LifeMovementType.CHALLENGE_RECOVERY_CREDIT, RECOVERY_CREDIT_QUANTITY, livesAfter,
                challengeId, null, createdUser);
    }

    /**
     * Debito por desafio desaprobado. Solo registra: los contadores ya los
     * actualizo el modulo de reservas antes de llamar.
     * @param accountId cuenta debitada
     * @param livesAfter currentLives ya actualizado por el modulo de reservas
     * @param challengeId desafio que provoco la perdida
     * @param description nota opcional
     * @param createdUser actor o proceso que registra el debito
     * @return asiento CHALLENGE_DEDUCT con quantity = -1
     */
    public static LivesLedgerEntryEntity challengeDeduct(UUID accountId, int livesAfter, String challengeId,
                                                         String description, String createdUser) {
        return create(accountId, LifeMovementType.CHALLENGE_DEDUCT, CHALLENGE_DEDUCT_QUANTITY, livesAfter,
                challengeId, description, createdUser);
    }

    /**
     * Debito de un desafio desaprobado cuyo cierre llego despues de que el job de
     * reservas trabadas libero el hold (#588). Como no hay vida reservada, se toma
     * una libre; si no queda ninguna (0 vidas, o todas reservadas por otros
     * intentos) el asiento vale cero, pero la perdida cuenta igual. Solo registra:
     * el caller ya actualizo los contadores.
     * @param accountId cuenta debitada
     * @param quantity cambio efectivo de vidas: -1, o 0 si no habia una vida libre
     * @param livesAfter currentLives resultante
     * @param challengeId intento que provoco la perdida (id_attempt de Motor)
     * @param createdUser actor o proceso que registra el debito
     * @return asiento CHALLENGE_DEDUCT con quantity -1 o 0
     */
    public static LivesLedgerEntryEntity lateChallengeDeduct(UUID accountId, int quantity, int livesAfter,
                                                             String challengeId, String createdUser) {
        requireOneOf(quantity, "late challenge deduct", CHALLENGE_DEDUCT_QUANTITY, 0);
        return create(accountId, LifeMovementType.CHALLENGE_DEDUCT, quantity, livesAfter, challengeId, null,
                createdUser);
    }

    /**
     * Perdida de una vida por rectificar un intento a desaprobado, sin escudo. Si la
     * cuenta no tenia vidas el asiento vale cero, pero la perdida existe igual.
     * @param accountId cuenta debitada
     * @param quantity cambio efectivo de vidas: -1, o 0 si no habia vidas
     * @param livesAfter currentLives resultante
     * @param challengeId intento rectificado (id_attempt de Motor)
     * @param createdUser actor o proceso que registra el ajuste
     * @param resultRevision revision de la rectificacion, 1 o mas
     * @return asiento CHALLENGE_LOSS_ADJUSTMENT_DEBIT
     */
    public static LivesLedgerEntryEntity lossAdjustmentDebit(UUID accountId, int quantity, int livesAfter,
                                                             String challengeId, String createdUser,
                                                             int resultRevision) {
        requireOneOf(quantity, "loss adjustment debit", CHALLENGE_DEDUCT_QUANTITY, 0);
        return withRevision(create(accountId, LifeMovementType.CHALLENGE_LOSS_ADJUSTMENT_DEBIT, quantity,
                livesAfter, challengeId, null, createdUser), resultRevision);
    }

    /**
     * Devolucion de la vida perdida al rectificar un intento a aprobado, truncada en el
     * maximo de PAR-12: puede valer cero.
     * @param accountId cuenta acreditada
     * @param quantity cambio efectivo de vidas: 0 o +1
     * @param livesAfter currentLives resultante
     * @param challengeId intento rectificado (id_attempt de Motor)
     * @param createdUser actor o proceso que registra el ajuste
     * @param resultRevision revision de la rectificacion, 1 o mas
     * @return asiento CHALLENGE_LOSS_ADJUSTMENT_CREDIT
     */
    public static LivesLedgerEntryEntity lossAdjustmentCredit(UUID accountId, int quantity, int livesAfter,
                                                              String challengeId, String createdUser,
                                                              int resultRevision) {
        requireOneOf(quantity, "loss adjustment credit", 0, RECOVERY_CREDIT_QUANTITY);
        return withRevision(create(accountId, LifeMovementType.CHALLENGE_LOSS_ADJUSTMENT_CREDIT, quantity,
                livesAfter, challengeId, null, createdUser), resultRevision);
    }

    /**
     * Se quita la vida de una recuperacion rectificada a desaprobado.
     * @param accountId cuenta debitada
     * @param livesAfter currentLives resultante
     * @param challengeId intento rectificado (id_attempt de Motor)
     * @param createdUser actor o proceso que registra el ajuste
     * @param resultRevision revision de la rectificacion, 1 o mas
     * @return asiento CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT con quantity = -1
     */
    public static LivesLedgerEntryEntity recoveryAdjustmentDebit(UUID accountId, int livesAfter,
                                                                 String challengeId, String createdUser,
                                                                 int resultRevision) {
        return withRevision(create(accountId, LifeMovementType.CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT,
                CHALLENGE_DEDUCT_QUANTITY, livesAfter, challengeId, null, createdUser), resultRevision);
    }

    /**
     * Se acredita la vida de una recuperacion rectificada a aprobado, truncada en el
     * maximo: puede valer cero.
     * @param accountId cuenta acreditada
     * @param quantity cambio efectivo de vidas: 0 o +1
     * @param livesAfter currentLives resultante
     * @param challengeId intento rectificado (id_attempt de Motor)
     * @param createdUser actor o proceso que registra el ajuste
     * @param resultRevision revision de la rectificacion, 1 o mas
     * @return asiento CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT
     */
    public static LivesLedgerEntryEntity recoveryAdjustmentCredit(UUID accountId, int quantity, int livesAfter,
                                                                  String challengeId, String createdUser,
                                                                  int resultRevision) {
        requireOneOf(quantity, "recovery adjustment credit", 0, RECOVERY_CREDIT_QUANTITY);
        return withRevision(create(accountId, LifeMovementType.CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT, quantity,
                livesAfter, challengeId, null, createdUser), resultRevision);
    }

    /**
     * Reversion de una recuperacion sin asiento (el alumno estaba en el maximo): no hay
     * original, el vinculo es el intento. Quita una vida entera.
     * @param accountId cuenta debitada
     * @param livesAfter currentLives resultante
     * @param challengeId intento revertido (id_attempt de Motor)
     * @param actorId quien la pidio
     * @param actorRole rol del actor
     * @param reason motivo, hasta 100 caracteres
     * @return asiento LIFE_REVERSAL sin original, con quantity = -1
     */
    public static LivesLedgerEntryEntity reversalWithoutOriginal(UUID accountId, int livesAfter,
                                                                 String challengeId, UUID actorId,
                                                                 ActorRole actorRole, String reason) {
        if (actorId == null || actorRole == null) {
            throw new InvalidLivesLedgerEntryException("A reversal requires the actor and the role that asked for it");
        }
        if (reason == null || reason.isBlank()) {
            throw new InvalidLivesLedgerEntryException("A reversal requires a reason");
        }
        LivesLedgerEntryEntity entry = create(accountId, LifeMovementType.LIFE_REVERSAL, CHALLENGE_DEDUCT_QUANTITY,
                livesAfter, challengeId, reason, actorId.toString());
        entry.performedByActorId = actorId;
        entry.performedByActorRole = actorRole;
        return entry;
    }

    /**
     * Asiento compensatorio de una reversion. A diferencia de monedas, las vidas tienen un
     * tope duro (el maximo de PAR-12): devolver una vida nunca puede dejar currentLives por
     * encima de el, asi que el asiento compensa como mucho al original, va en el sentido
     * contrario y puede ser cero. Quien lo pide calcula la cantidad con el maximo.
     * @param original asiento revertido; no puede ser a su vez una reversion
     * @param quantity cambio efectivo de currentLives, opuesto al del original y no mayor
     * @param livesAfter currentLives resultante
     * @param actorId quien pidio la reversion
     * @param actorRole rol con el que la pidio
     * @param reason motivo, obligatorio y de hasta 100 caracteres
     * @return asiento LIFE_REVERSAL de la misma cuenta, enlazado al original
     */
    public static LivesLedgerEntryEntity reversal(LivesLedgerEntryEntity original, int quantity, int livesAfter,
                                                  UUID actorId, ActorRole actorRole, String reason) {
        if (original == null) {
            throw new InvalidLivesLedgerEntryException("The reversed entry is required");
        }
        if (original.movementType == LifeMovementType.LIFE_REVERSAL) {
            throw new InvalidLivesLedgerEntryException("A reversal entry cannot be reversed");
        }
        boolean sameDirection = quantity != 0 && Integer.signum(quantity) == Integer.signum(original.quantity);
        if (sameDirection || Math.abs(quantity) > Math.abs(original.quantity)) {
            throw new InvalidLivesLedgerEntryException(
                    "A reversal goes against its original and never moves more lives than it");
        }
        if (actorId == null || actorRole == null) {
            throw new InvalidLivesLedgerEntryException("A reversal requires the actor and the role that asked for it");
        }
        if (reason == null || reason.isBlank()) {
            throw new InvalidLivesLedgerEntryException("A reversal requires a reason");
        }
        LivesLedgerEntryEntity entry = create(original.accountId, LifeMovementType.LIFE_REVERSAL, quantity,
                livesAfter, original.sourceReferenceId, reason, actorId.toString());
        entry.reversionOfId = original.id;
        entry.performedByActorId = actorId;
        entry.performedByActorRole = actorRole;
        return entry;
    }

    // Un ajuste lleva siempre la revision de su rectificacion.
    private static LivesLedgerEntryEntity withRevision(LivesLedgerEntryEntity entry, int resultRevision) {
        if (resultRevision < FIRST_RESULT_REVISION) {
            throw new InvalidLivesLedgerEntryException("A result revision starts at 1");
        }
        entry.resultRevision = resultRevision;
        return entry;
    }

    private static LivesLedgerEntryEntity create(UUID accountId, LifeMovementType movementType, int quantity,
                                                 int livesAfter, String sourceReferenceId, String description,
                                                 String createdUser) {
        if (accountId == null) {
            throw new InvalidLivesLedgerEntryException("Account id is required");
        }
        requireNonNegative(livesAfter, "lives after");
        requireIdentifier(sourceReferenceId, "source reference");
        requireUuid(createdUser, "created user");
        if (description != null && description.length() > DESCRIPTION_LENGTH) {
            throw new InvalidLivesLedgerEntryException(
                    "Description cannot exceed " + DESCRIPTION_LENGTH + " characters");
        }
        LivesLedgerEntryEntity entry = new LivesLedgerEntryEntity();
        entry.id = UUID.randomUUID();
        entry.accountId = accountId;
        entry.movementType = movementType;
        entry.quantity = quantity;
        entry.livesAfter = livesAfter;
        entry.sourceReferenceId = sourceReferenceId;
        entry.description = description;
        entry.createdDatetime = LocalDateTime.now().truncatedTo(ChronoUnit.MICROS);
        entry.lastUpdatedDatetime = entry.createdDatetime;
        entry.createdUser = createdUser;
        entry.lastUpdatedUser = createdUser;
        entry.isActive = Boolean.TRUE;
        return entry;
    }

    private static void requireOneOf(int value, String field, int first, int second) {
        if (value != first && value != second) {
            throw new InvalidLivesLedgerEntryException(FIELD_PREFIX + field + " must be " + first + " or " + second);
        }
    }

    private static void requireNonNegative(int value, String field) {
        if (value < 0) {
            throw new InvalidLivesLedgerEntryException(FIELD_PREFIX + field + " cannot be negative");
        }
    }

    private static void requireUuid(String value, String field) {
        requireIdentifier(value, field);
        boolean canonical;
        try {
            // fromString acepta formas abreviadas como "1-1-1-1-1": se exige la canonica.
            canonical = UUID.fromString(value).toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException notUuid) {
            throw new InvalidLivesLedgerEntryException(FIELD_PREFIX + field + " must be a UUID", notUuid);
        }
        if (!canonical) {
            throw new InvalidLivesLedgerEntryException(FIELD_PREFIX + field + " must be a UUID");
        }
    }

    private static void requireIdentifier(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new InvalidLivesLedgerEntryException(FIELD_PREFIX + field + " is required");
        }
        if (value.length() > IDENTIFIER_LENGTH) {
            throw new InvalidLivesLedgerEntryException(
                    FIELD_PREFIX + field + " cannot exceed " + IDENTIFIER_LENGTH + " characters");
        }
    }
}
