package ar.edu.utn.frc.tup.p4.repositories.lives;

import ar.edu.utn.frc.tup.p4.dtos.lives.LivesLedgerEntryView;
import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import java.time.ZonedDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Frontera de persistencia del ledger de vidas.
 *
 * <p>A proposito no expone update ni delete, ni un save que pueda hacer merge
 * sobre un asiento existente: un asiento se inserta una vez y despues solo se lee.
 * Toda lectura se acota a una cuenta (alumno + cohorte); nunca se mezclan cuentas.</p>
 */
@SuppressWarnings("PMD.CommentSize") // Checkstyle exige @param por parametro: el javadoc supera 6 lineas
public interface LivesLedgerRepository {

    /**
     * Inserta un asiento nuevo dentro de la transaccion del llamador, sin commitear.
     * Hace flush para que una violacion de restriccion (por ejemplo un segundo
     * INITIAL_CREDIT de la misma cuenta) salga aca y no en un flush posterior. La
     * violacion se propaga: el llamador no debe atraparla y seguir escribiendo en
     * la misma transaccion, que queda marcada para rollback.
     * @param entry asiento validado y todavia no persistido
     * @throws org.springframework.transaction.IllegalTransactionStateException sin transaccion de escritura
     */
    void insert(LivesLedgerEntryEntity entry);

    /**
     * Busca un asiento por id, solo si pertenece a la cuenta indicada.
     * @param entryId identificador del asiento
     * @param accountId cuenta a la que debe pertenecer
     * @return el asiento, o vacio si no existe o es de otra cuenta
     * @throws org.springframework.dao.InvalidDataAccessApiUsageException si falta la cuenta
     */
    Optional<LivesLedgerEntryEntity> findByIdAndAccountId(UUID entryId, UUID accountId);

    /**
     * Busca la reversion de un asiento con una lectura con lock (FOR UPDATE), asi
     * ve una reversion confirmada mientras se esperaba el lock de la cuenta. El
     * UNIQUE de reversion_of_id es la ultima defensa contra dos reversiones.
     * <p>Quien la llama corre en READ COMMITTED: si todavia no hay reversion, en
     * REPEATABLE READ el FOR UPDATE toma un gap lock sobre uq_lives_ledgers_reversion_of
     * y puede bloquear la reversion de otra cuenta, que el lock de la cuenta no serializa.</p>
     * @param originalId asiento original
     * @return la reversion, o vacio si todavia no se revirtio
     * @throws org.springframework.transaction.IllegalTransactionStateException sin transaccion de escritura
     * @throws org.springframework.dao.InvalidDataAccessApiUsageException si falta el asiento original
     */
    Optional<LivesLedgerEntryEntity> findReversalOfForUpdate(UUID originalId);

    /**
     * Busca el asiento que un intento dejo en las vidas de la cuenta: la perdida
     * (CHALLENGE_DEDUCT) o el credito de recuperacion (CHALLENGE_RECOVERY_CREDIT). Hay a lo
     * sumo uno, porque un intento se cierra una sola vez por cuenta.
     * @param accountId cuenta del intento
     * @param challengeId intento, guardado como sourceReferenceId
     * @return el asiento, o vacio si el intento no movio vidas
     * @throws org.springframework.dao.InvalidDataAccessApiUsageException si falta la cuenta
     */
    Optional<LivesLedgerEntryEntity> findAttemptEntry(UUID accountId, String challengeId);

    /**
     * Busca el ultimo asiento de la familia de perdida del intento: la perdida del cierre
     * (CHALLENGE_DEDUCT) o un ajuste de rectificacion (debito o credito). Es el que dice si
     * hoy el intento le cuesta una vida al alumno.
     * @param accountId cuenta del intento
     * @param challengeId id_attempt de Motor
     * @return el asiento mas nuevo de la familia, o vacio si el intento no movio vidas
     */
    Optional<LivesLedgerEntryEntity> findLatestLossEntry(UUID accountId, String challengeId);

    /**
     * Busca el ultimo asiento de la familia de recuperacion del intento: el credito del
     * cierre (CHALLENGE_RECOVERY_CREDIT) o un ajuste de rectificacion (debito o credito).
     * @param accountId cuenta del intento
     * @param challengeId id_attempt de Motor
     * @return el asiento mas nuevo de la familia, o vacio si no hubo ninguno
     */
    Optional<LivesLedgerEntryEntity> findLatestRecoveryEntry(UUID accountId, String challengeId);

    /**
     * Indica si el intento ya fue revertido: existe un LIFE_REVERSAL de la cuenta con la
     * referencia del intento, tenga o no asiento original.
     * @param accountId cuenta del intento
     * @param challengeId id_attempt de Motor
     * @return true si el intento ya tiene una reversion de vidas
     */
    boolean existsReversalForAttempt(UUID accountId, String challengeId);

    /**
     * Busca el asiento LIFE_REVERSAL de un intento, si existe.
     * @param accountId cuenta del intento
     * @param challengeId id_attempt de Motor
     * @return el asiento de reversion, o vacio si no fue revertido
     */
    default Optional<LivesLedgerEntryEntity> findReversalEntryForAttempt(UUID accountId, String challengeId) {
        return Optional.empty();
    }

    /**
     * Lista todos los asientos de la cuenta para una referencia (por ejemplo un attempt_id),
     * en orden cronologico (createdDatetime ASC, id ASC).
     * @param accountId cuenta del intento
     * @param sourceReferenceId referencia del intento
     * @return asientos del intento
     */
    default List<LivesLedgerEntryEntity> findAllByAccountAndReference(UUID accountId, String sourceReferenceId) {
        return List.of();
    }

    /**
     * Indica si la cuenta ya tiene su asiento INITIAL_CREDIT. Es una verificacion
     * previa: la garantia real contra dos inicializaciones es el indice unico.
     * @param accountId cuenta a verificar
     * @return true si ya existe el asiento inicial
     * @throws org.springframework.dao.InvalidDataAccessApiUsageException si falta la cuenta
     */
    boolean existsInitialCredit(UUID accountId);

    /**
     * Lo que sumQuantity, sumNetLivesLost y existsInitialCredit dan para cada cuenta,
     * para todo un lote en una sola consulta. Es para la conciliacion por lotes.
     * @param accountIds cuentas del lote
     * @return las sumas por cuenta; una cuenta sin ningun asiento no aparece
     */
    Map<UUID, LivesLedgerSums> reconciliationSums(Collection<UUID> accountIds);

    /**
     * Indica si una orden de Mercado ya acredito vidas (LIFE_PURCHASE_CREDIT con ese
     * orderId), en cualquier cuenta. La garantia real es el indice unico.
     * @param orderId orden de compra, guardada como sourceReferenceId
     * @return true si ya existe el asiento de esa orden
     */
    boolean existsPurchaseCredit(String orderId);

    /**
     * Devuelve una pagina del historial de una cuenta, en orden fijo del mas nuevo
     * al mas viejo (createdDatetime DESC, id DESC). La reversion de cada fila se
     * resuelve en la misma consulta, acotada a la cuenta y sin filtro de fechas.
     * Las fechas pueden venir en cualquier zona: se compara el instante.
     * @param accountId cuenta duena del historial
     * @param from limite inferior inclusivo, o null para no filtrar
     * @param to limite superior exclusivo, o null para no filtrar
     * @param page numero de pagina, desde cero
     * @param size tamano de pagina, entre 1 y JpaLivesLedgerRepository.MAX_PAGE_SIZE
     * @return filas de la pagina; vacia si la pagina queda mas alla de cualquier fila posible
     * @throws org.springframework.dao.InvalidDataAccessApiUsageException si falta la cuenta o paginado/ventana son invalidos
     */
    List<LivesLedgerEntryView> findAccountPage(UUID accountId, ZonedDateTime from, ZonedDateTime to,
                                               int page, int size);

    /**
     * Cuenta las filas que devolverian los mismos filtros de findAccountPage.
     * @param accountId cuenta duena del historial
     * @param from limite inferior inclusivo, o null para no filtrar
     * @param to limite superior exclusivo, o null para no filtrar
     * @return cantidad total de filas
     * @throws org.springframework.dao.InvalidDataAccessApiUsageException si falta la cuenta o la ventana esta invertida
     */
    long countAccountEntries(UUID accountId, ZonedDateTime from, ZonedDateTime to);

    /**
     * Reconstruye currentLives: suma de quantity de todos los asientos de la
     * cuenta, incluidos los de cero, los revertidos y sus reversiones.
     * @param accountId cuenta a reconstruir
     * @return suma de quantity, cero si no hay asientos
     * @throws org.springframework.dao.InvalidDataAccessApiUsageException si falta la cuenta
     */
    long sumQuantity(UUID accountId);

    /**
     * Reconstruye totalLivesLost: magnitud de los CHALLENGE_DEDUCT menos la perdida que
     * deshace cada LIFE_REVERSAL cuyo original es un CHALLENGE_DEDUCT de la misma cuenta
     * (una por reversion, aunque su asiento valga cero en el maximo). Los creditos y sus
     * reversiones no cuentan.
     * @param accountId cuenta a reconstruir
     * @return perdidas netas segun el ledger
     * @throws org.springframework.dao.InvalidDataAccessApiUsageException si falta la cuenta
     */
    long sumNetLivesLost(UUID accountId);
}
