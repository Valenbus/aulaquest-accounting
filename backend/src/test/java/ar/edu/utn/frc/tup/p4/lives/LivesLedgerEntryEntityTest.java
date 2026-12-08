package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.lives.InvalidLivesLedgerEntryException;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reglas de cada tipo de movimiento de vidas, validadas antes de tocar la base.
 */
class LivesLedgerEntryEntityTest {

    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final String USER = "3f1c2b7a-9d4e-4c61-8a2b-5e6f7a8b9c0d";

    @Test
    @DisplayName("INITIAL_CREDIT parte de cero: quantity = livesAfter = initialLives")
    void initialCreditStartsFromZero() {
        LivesLedgerEntryEntity entry = LivesLedgerEntryEntity.initialCredit(ACCOUNT, 3, "enr-1", USER);

        assertAll(
                () -> assertEquals(LifeMovementType.INITIAL_CREDIT, entry.getMovementType(), "tipo"),
                () -> assertEquals(3, entry.getQuantity(), "quantity"),
                () -> assertEquals(3, entry.getLivesAfter(), "livesAfter"),
                () -> assertEquals("enr-1", entry.getSourceReferenceId(), "referencia de matricula"),
                () -> assertNull(entry.getReversionOfId(), "no es una reversion"),
                () -> assertTrue(entry.getIsActive(), "is_active siempre true"),
                () -> assertEquals(USER, entry.getLastUpdatedUser(), "last_updated_user = created_user"));
    }

    @Test
    @DisplayName("INITIAL_CREDIT con cero vidas es valido si PAR-12 lo permite")
    void initialCreditAcceptsZero() {
        LivesLedgerEntryEntity entry = LivesLedgerEntryEntity.initialCredit(ACCOUNT, 0, "enr-1", USER);

        assertEquals(0, entry.getQuantity(), "el asiento inicial representa el valor real, aunque sea cero");
    }

    @Test
    @DisplayName("INITIAL_CREDIT negativo se rechaza")
    void initialCreditRejectsNegative() {
        assertThrows(InvalidLivesLedgerEntryException.class,
                () -> LivesLedgerEntryEntity.initialCredit(ACCOUNT, -1, "enr-1", USER),
                "no existe un valor inicial negativo");
    }

    @Test
    @DisplayName("LIFE_PURCHASE_CREDIT registra el delta aplicado, incluso cero")
    void purchaseCreditRecordsAppliedDeltaIncludingZero() {
        LivesLedgerEntryEntity full = LivesLedgerEntryEntity.purchaseCredit(ACCOUNT, 0, 3, "ord-1", USER);
        LivesLedgerEntryEntity partial = LivesLedgerEntryEntity.purchaseCredit(ACCOUNT, 1, 3, "ord-2", USER);

        assertAll(
                () -> assertEquals(0, full.getQuantity(), "compra al maximo: asiento cero"),
                () -> assertEquals(1, partial.getQuantity(), "compra truncada: solo el delta real"),
                () -> assertEquals(LifeMovementType.LIFE_PURCHASE_CREDIT, partial.getMovementType(), "tipo"),
                () -> assertEquals("ord-2", partial.getSourceReferenceId(), "una compra usa orderId"));
    }

    @Test
    @DisplayName("LIFE_PURCHASE_CREDIT rechaza delta negativo o livesAfter menor que el delta")
    void purchaseCreditRejectsIncompatibleNumbers() {
        assertAll(
                () -> assertThrows(InvalidLivesLedgerEntryException.class,
                        () -> LivesLedgerEntryEntity.purchaseCredit(ACCOUNT, -1, 2, "ord-1", USER),
                        "una compra nunca se convierte en debito"),
                () -> assertThrows(InvalidLivesLedgerEntryException.class,
                        () -> LivesLedgerEntryEntity.purchaseCredit(ACCOUNT, 2, 1, "ord-1", USER),
                        "no se puede terminar con menos vidas que las acreditadas"));
    }

    @Test
    @DisplayName("CHALLENGE_DEDUCT siempre registra -1 con el livesAfter ya aplicado")
    void challengeDeductIsAlwaysMinusOne() {
        LivesLedgerEntryEntity entry = LivesLedgerEntryEntity.challengeDeduct(ACCOUNT, 2, "chl-450", null, USER);

        assertAll(
                () -> assertEquals(LifeMovementType.CHALLENGE_DEDUCT, entry.getMovementType(), "tipo"),
                () -> assertEquals(-1, entry.getQuantity(), "la perdida del modelo vigente es una vida"),
                () -> assertEquals(2, entry.getLivesAfter(), "registra el valor ya actualizado por reservas"),
                () -> assertEquals("chl-450", entry.getSourceReferenceId(), "una perdida usa challengeId"));
    }

    @Test
    @DisplayName("livesAfter negativo se rechaza en cualquier tipo")
    void rejectsNegativeLivesAfter() {
        assertThrows(InvalidLivesLedgerEntryException.class,
                () -> LivesLedgerEntryEntity.challengeDeduct(ACCOUNT, -1, "chl-450", null, USER),
                "nunca hay vidas negativas");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "0123456789012345678901234567890123456"})
    @DisplayName("la referencia de negocio es obligatoria y entra en CHAR(36)")
    void rejectsInvalidSourceReference(String reference) {
        assertThrows(InvalidLivesLedgerEntryException.class,
                () -> LivesLedgerEntryEntity.purchaseCredit(ACCOUNT, 1, 1, reference, USER),
                "sin referencia valida no hay trazabilidad del movimiento");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @DisplayName("el usuario de auditoria es obligatorio")
    void rejectsMissingCreatedUser(String user) {
        assertThrows(InvalidLivesLedgerEntryException.class,
                () -> LivesLedgerEntryEntity.initialCredit(ACCOUNT, 3, "enr-1", user),
                "created_user es NOT NULL");
    }

    @ParameterizedTest
    @ValueSource(strings = {"system", "tema-08-accounting", "1-1-1-1-1", "3f1c2b7a9d4e4c618a2b5e6f7a8b9c0d"})
    @DisplayName("el usuario de auditoria tiene que ser un UUID canonico, como X-User-Id")
    void rejectsCreatedUserThatIsNotAUuid(String user) {
        assertThrows(InvalidLivesLedgerEntryException.class,
                () -> LivesLedgerEntryEntity.initialCredit(ACCOUNT, 3, "enr-1", user),
                "created_user es CHAR(36) con el mismo formato que X-User-Id");
    }

    @Test
    @DisplayName("la fecha de registro la fija la fabrica, igual para creacion y ultima actualizacion")
    void setsCreationDatetimeOnce() {
        LivesLedgerEntryEntity entry = LivesLedgerEntryEntity.initialCredit(ACCOUNT, 3, "enr-1", USER);

        assertAll(
                () -> assertNotNull(entry.getCreatedDatetime(), "nace con fecha"),
                () -> assertEquals(entry.getCreatedDatetime(), entry.getLastUpdatedDatetime(),
                        "un asiento nunca se actualiza"));
    }

    @Test
    @DisplayName("la cuenta es obligatoria y la descripcion no supera 100 caracteres")
    void rejectsMissingAccountAndLongDescription() {
        assertAll(
                () -> assertThrows(InvalidLivesLedgerEntryException.class,
                        () -> LivesLedgerEntryEntity.initialCredit(null, 3, "enr-1", USER),
                        "todo asiento pertenece a una cuenta"),
                () -> assertThrows(InvalidLivesLedgerEntryException.class,
                        () -> LivesLedgerEntryEntity.challengeDeduct(ACCOUNT, 1, "chl-1", "x".repeat(101), USER),
                        "description es VARCHAR(100)"));
    }

    @Test
    @DisplayName("cada asiento nace con un id propio")
    void eachEntryGetsItsOwnId() {
        LivesLedgerEntryEntity first = LivesLedgerEntryEntity.purchaseCredit(ACCOUNT, 1, 1, "ord-1", USER);
        LivesLedgerEntryEntity second = LivesLedgerEntryEntity.purchaseCredit(ACCOUNT, 1, 2, "ord-1", USER);

        assertNotEquals(first.getId(), second.getId(), "dos asientos nunca comparten id");
    }

    @Test
    @DisplayName("CHALLENGE_RECOVERY_CREDIT siempre acredita +1 con la referencia del desafio")
    void recoveryCreditIsAlwaysOneLife() {
        LivesLedgerEntryEntity entry = LivesLedgerEntryEntity.recoveryCredit(ACCOUNT, 1, "chl-1", USER);

        assertAll(
                () -> assertEquals(LifeMovementType.CHALLENGE_RECOVERY_CREDIT, entry.getMovementType(), "tipo"),
                () -> assertEquals(1, entry.getQuantity(), "una vida"),
                () -> assertEquals(1, entry.getLivesAfter(), "livesAfter"),
                () -> assertEquals("chl-1", entry.getSourceReferenceId(), "challengeId"),
                () -> assertNull(entry.getReversionOfId(), "no es una reversion"));
    }

    @Test
    @DisplayName("CHALLENGE_RECOVERY_CREDIT con livesAfter menor a 1 se rechaza")
    void recoveryCreditRejectsImpossibleLivesAfter() {
        assertThrows(InvalidLivesLedgerEntryException.class,
                () -> LivesLedgerEntryEntity.recoveryCredit(ACCOUNT, 0, "chl-1", USER),
                "despues de acreditar una vida no puede quedar en cero");
    }

    // ------------------------------------------------------------------ reversion

    private static final UUID ADMIN = UUID.fromString("7c9e6679-7425-40de-944b-e07fc1f90ae7");

    private static LivesLedgerEntryEntity loss() {
        return LivesLedgerEntryEntity.challengeDeduct(ACCOUNT, 1, "chl-1", null, USER);
    }

    @Test
    @DisplayName("La reversion de una perdida devuelve la vida, apunta al original y guarda quien la pidio")
    void reversalOfALossLinksTheOriginalAndTheActor() {
        LivesLedgerEntryEntity original = loss();

        LivesLedgerEntryEntity reversal = LivesLedgerEntryEntity.reversal(original, 1, 2, ADMIN, ActorRole.ADMIN,
                "Apelacion aceptada");

        assertAll(
                () -> assertEquals(LifeMovementType.LIFE_REVERSAL, reversal.getMovementType(), "tipo"),
                () -> assertEquals(ACCOUNT, reversal.getAccountId(), "misma cuenta que el original"),
                () -> assertEquals(1, reversal.getQuantity(), "devuelve la vida"),
                () -> assertEquals(2, reversal.getLivesAfter(), "livesAfter"),
                () -> assertEquals(original.getId(), reversal.getReversionOfId(), "apunta al original"),
                () -> assertEquals("chl-1", reversal.getSourceReferenceId(), "la referencia del original"),
                () -> assertEquals(ADMIN, reversal.getPerformedByActorId(), "quien la pidio"),
                () -> assertEquals(ActorRole.ADMIN, reversal.getPerformedByActorRole(), "con que rol"),
                () -> assertEquals("Apelacion aceptada", reversal.getDescription(), "el motivo"),
                () -> assertEquals(ADMIN.toString(), reversal.getCreatedUser(), "created_user es el ADMIN"));
    }

    @Test
    @DisplayName("Un profesor puede pedir la reversion y queda guardado con su rol")
    void aProfessorCanAskForTheReversal() {
        LivesLedgerEntryEntity reversal = LivesLedgerEntryEntity.reversal(loss(), 1, 2, ADMIN,
                ActorRole.PROFESSOR, "Intento invalidado");

        assertEquals(ActorRole.PROFESSOR, reversal.getPerformedByActorRole());
    }

    @Test
    @DisplayName("En el maximo de PAR-12 la reversion de una perdida se trunca y vale cero")
    void reversalOfALossAtTheMaximumIsZero() {
        LivesLedgerEntryEntity reversal = LivesLedgerEntryEntity.reversal(loss(), 0, 3, ADMIN, ActorRole.ADMIN,
                "Apelacion");

        assertAll(
                () -> assertEquals(0, reversal.getQuantity(), "no mueve vidas"),
                () -> assertEquals(3, reversal.getLivesAfter(), "la cuenta no pasa del maximo"));
    }

    @Test
    @DisplayName("La reversion de un credito va en sentido contrario, negativa")
    void reversalOfACreditGoesTheOtherWay() {
        LivesLedgerEntryEntity purchase = LivesLedgerEntryEntity.purchaseCredit(ACCOUNT, 2, 3, "ord-1", USER);

        LivesLedgerEntryEntity reversal = LivesLedgerEntryEntity.reversal(purchase, -2, 1, ADMIN, ActorRole.ADMIN,
                "Compra anulada");

        assertAll(
                () -> assertEquals(-2, reversal.getQuantity(), "misma magnitud, signo invertido"),
                () -> assertEquals("ord-1", reversal.getSourceReferenceId(), "la referencia del original"));
    }

    @Test
    @DisplayName("Una reversion nunca mueve mas vidas que el original ni va en su mismo sentido")
    void reversalNeverMovesMoreThanItsOriginal() {
        LivesLedgerEntryEntity original = loss();
        assertAll(
                () -> assertThrows(InvalidLivesLedgerEntryException.class, () -> LivesLedgerEntryEntity.reversal(
                        original, 2, 3, ADMIN, ActorRole.ADMIN, "Apelacion"), "mas que el original"),
                () -> assertThrows(InvalidLivesLedgerEntryException.class, () -> LivesLedgerEntryEntity.reversal(
                        original, -1, 0, ADMIN, ActorRole.ADMIN, "Apelacion"), "en el mismo sentido"));
    }

    @Test
    @DisplayName("Los asientos comunes no tienen actor de reversion")
    void ordinaryEntriesHaveNoReversalActor() {
        LivesLedgerEntryEntity entry = loss();
        assertNull(entry.getPerformedByActorId());
        assertNull(entry.getPerformedByActorRole());
    }

    @Test
    @DisplayName("Una reversion no se revierte")
    void reversalOfAReversalIsRejected() {
        LivesLedgerEntryEntity reversal = LivesLedgerEntryEntity.reversal(loss(), 1, 2, ADMIN, ActorRole.ADMIN,
                "Apelacion");
        assertThrows(InvalidLivesLedgerEntryException.class,
                () -> LivesLedgerEntryEntity.reversal(reversal, -1, 1, ADMIN, ActorRole.ADMIN, "Otra"));
    }

    @Test
    @DisplayName("Una reversion exige el original, el actor, el rol y un motivo")
    void reversalRequiresItsData() {
        LivesLedgerEntryEntity original = loss();
        assertAll(
                () -> assertThrows(InvalidLivesLedgerEntryException.class,
                        () -> LivesLedgerEntryEntity.reversal(null, 1, 2, ADMIN, ActorRole.ADMIN, "Apelacion")),
                () -> assertThrows(InvalidLivesLedgerEntryException.class,
                        () -> LivesLedgerEntryEntity.reversal(original, 1, 2, null, ActorRole.ADMIN, "Apelacion")),
                () -> assertThrows(InvalidLivesLedgerEntryException.class,
                        () -> LivesLedgerEntryEntity.reversal(original, 1, 2, ADMIN, null, "Apelacion")),
                () -> assertThrows(InvalidLivesLedgerEntryException.class,
                        () -> LivesLedgerEntryEntity.reversal(original, 1, 2, ADMIN, ActorRole.ADMIN, " ")),
                () -> assertThrows(InvalidLivesLedgerEntryException.class,
                        () -> LivesLedgerEntryEntity.reversal(original, 1, 2, ADMIN, ActorRole.ADMIN,
                                "x".repeat(101))));
    }

    @Test
    @DisplayName("Los ajustes de pérdida: -1 o 0 al perder la vida, 0 o +1 al devolverla; ninguno es una reversión")
    void lossAdjustmentsHaveTheirOwnSigns() {
        LivesLedgerEntryEntity lost = LivesLedgerEntryEntity.lossAdjustmentDebit(ACCOUNT, -1, 1, "att-1", USER, 1);
        LivesLedgerEntryEntity lostAtZero = LivesLedgerEntryEntity.lossAdjustmentDebit(ACCOUNT, 0, 0, "att-1", USER, 1);
        LivesLedgerEntryEntity back = LivesLedgerEntryEntity.lossAdjustmentCredit(ACCOUNT, 1, 3, "att-1", USER, 1);
        LivesLedgerEntryEntity backAtMaximum = LivesLedgerEntryEntity.lossAdjustmentCredit(ACCOUNT, 0, 3, "att-1",
                USER, 1);

        assertAll(
                () -> assertEquals(LifeMovementType.CHALLENGE_LOSS_ADJUSTMENT_DEBIT, lost.getMovementType()),
                () -> assertEquals(-1, lost.getQuantity()),
                () -> assertEquals(0, lostAtZero.getQuantity()),
                () -> assertEquals(LifeMovementType.CHALLENGE_LOSS_ADJUSTMENT_CREDIT, back.getMovementType()),
                () -> assertEquals(1, back.getQuantity()),
                () -> assertEquals(0, backAtMaximum.getQuantity()),
                () -> assertEquals("att-1", lost.getSourceReferenceId(), "referencia: el intento"),
                () -> assertNull(lost.getReversionOfId(), "no es una reversión"),
                () -> assertNull(lost.getPerformedByActorId(), "sin actor"),
                () -> assertNull(back.getPerformedByActorRole(), "sin rol"));
    }

    @Test
    @DisplayName("El débito de un cierre tardío (#588) es CHALLENGE_DEDUCT de -1 o 0, nunca otro valor")
    void aLateChallengeDeductIsMinusOneOrZero() {
        LivesLedgerEntryEntity lost = LivesLedgerEntryEntity.lateChallengeDeduct(ACCOUNT, -1, 2, "att-1", USER);
        LivesLedgerEntryEntity atZero = LivesLedgerEntryEntity.lateChallengeDeduct(ACCOUNT, 0, 0, "att-1", USER);

        assertAll(
                () -> assertEquals(LifeMovementType.CHALLENGE_DEDUCT, lost.getMovementType()),
                () -> assertEquals(-1, lost.getQuantity()),
                () -> assertEquals(0, atZero.getQuantity()),
                () -> assertThrows(InvalidLivesLedgerEntryException.class,
                        () -> LivesLedgerEntryEntity.lateChallengeDeduct(ACCOUNT, -2, 0, "att-1", USER)),
                () -> assertThrows(InvalidLivesLedgerEntryException.class,
                        () -> LivesLedgerEntryEntity.lateChallengeDeduct(ACCOUNT, 1, 3, "att-1", USER)));
    }

    @Test
    @DisplayName("Cada ajuste guarda la revisión de su rectificación, que empieza en 1")
    void eachAdjustmentKeepsTheRevisionOfItsRectification() {
        assertAll(
                () -> assertEquals(2, LivesLedgerEntryEntity.lossAdjustmentDebit(ACCOUNT, -1, 1, "att-1", USER, 2)
                        .getResultRevision()),
                () -> assertEquals(3, LivesLedgerEntryEntity.lossAdjustmentCredit(ACCOUNT, 1, 2, "att-1", USER, 3)
                        .getResultRevision()),
                () -> assertEquals(4, LivesLedgerEntryEntity.recoveryAdjustmentDebit(ACCOUNT, 1, "att-1", USER, 4)
                        .getResultRevision()),
                () -> assertEquals(5, LivesLedgerEntryEntity.recoveryAdjustmentCredit(ACCOUNT, 1, 2, "att-1", USER,
                        5).getResultRevision()),
                () -> assertThrows(InvalidLivesLedgerEntryException.class,
                        () -> LivesLedgerEntryEntity.lossAdjustmentDebit(ACCOUNT, -1, 1, "att-1", USER, 0)));
    }

    @Test
    @DisplayName("Un ajuste de pérdida con una cantidad que no le corresponde se rechaza antes de la base")
    void aLossAdjustmentWithAWrongQuantityIsRefused() {
        assertThrows(InvalidLivesLedgerEntryException.class,
                () -> LivesLedgerEntryEntity.lossAdjustmentDebit(ACCOUNT, 1, 2, "att-1", USER, 1));
        assertThrows(InvalidLivesLedgerEntryException.class,
                () -> LivesLedgerEntryEntity.lossAdjustmentDebit(ACCOUNT, -2, 0, "att-1", USER, 1));
        assertThrows(InvalidLivesLedgerEntryException.class,
                () -> LivesLedgerEntryEntity.lossAdjustmentCredit(ACCOUNT, -1, 2, "att-1", USER, 1));
        assertThrows(InvalidLivesLedgerEntryException.class,
                () -> LivesLedgerEntryEntity.lossAdjustmentCredit(ACCOUNT, 2, 3, "att-1", USER, 1));
    }

    @Test
    @DisplayName("Los ajustes de recuperación: quitar es siempre -1; acreditar es 0 o +1")
    void recoveryAdjustmentsHaveTheirOwnSigns() {
        LivesLedgerEntryEntity taken = LivesLedgerEntryEntity.recoveryAdjustmentDebit(ACCOUNT, 1, "att-1", USER, 1);
        LivesLedgerEntryEntity granted = LivesLedgerEntryEntity.recoveryAdjustmentCredit(ACCOUNT, 1, 2, "att-1",
                USER, 1);
        LivesLedgerEntryEntity grantedAtMaximum = LivesLedgerEntryEntity.recoveryAdjustmentCredit(ACCOUNT, 0, 3,
                "att-1", USER, 1);

        assertAll(
                () -> assertEquals(LifeMovementType.CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT, taken.getMovementType()),
                () -> assertEquals(-1, taken.getQuantity()),
                () -> assertEquals(LifeMovementType.CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT, granted.getMovementType()),
                () -> assertEquals(1, granted.getQuantity()),
                () -> assertEquals(0, grantedAtMaximum.getQuantity()));
        assertThrows(InvalidLivesLedgerEntryException.class,
                () -> LivesLedgerEntryEntity.recoveryAdjustmentCredit(ACCOUNT, 2, 3, "att-1", USER, 1));
    }

    @Test
    @DisplayName("La reversión sin original quita una vida, apunta al intento y guarda quién la pidió")
    void aReversalWithoutOriginalPointsAtTheAttempt() {
        UUID actor = UUID.fromString("5d2d7f3a-1f0e-4b53-9d0b-2f6a1d8b7c11");

        LivesLedgerEntryEntity entry = LivesLedgerEntryEntity.reversalWithoutOriginal(ACCOUNT, 2, "att-1", actor,
                ActorRole.PROFESSOR, "Intento invalidado");

        assertAll(
                () -> assertEquals(LifeMovementType.LIFE_REVERSAL, entry.getMovementType()),
                () -> assertEquals(-1, entry.getQuantity()),
                () -> assertEquals(2, entry.getLivesAfter()),
                () -> assertEquals("att-1", entry.getSourceReferenceId()),
                () -> assertNull(entry.getReversionOfId(), "no hay original"),
                () -> assertEquals(actor, entry.getPerformedByActorId()),
                () -> assertEquals(ActorRole.PROFESSOR, entry.getPerformedByActorRole()),
                () -> assertEquals("Intento invalidado", entry.getDescription()));
        assertThrows(InvalidLivesLedgerEntryException.class, () -> LivesLedgerEntryEntity.reversalWithoutOriginal(
                ACCOUNT, 2, "att-1", null, ActorRole.PROFESSOR, "Motivo"));
        assertThrows(InvalidLivesLedgerEntryException.class, () -> LivesLedgerEntryEntity.reversalWithoutOriginal(
                ACCOUNT, 2, "att-1", actor, ActorRole.PROFESSOR, " "));
    }
}
