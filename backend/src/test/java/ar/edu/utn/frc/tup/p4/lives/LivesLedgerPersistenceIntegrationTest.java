package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;

import ar.edu.utn.frc.tup.p4.dtos.lives.LivesLedgerEntryView;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.repositories.lives.JpaLivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import jakarta.persistence.EntityManager;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Grupo A del plan de Persona 3: el ledger de vidas contra MySQL real.
 *
 * <p>Las FKs, el indice unico funcional de INITIAL_CREDIT, los CHECK y la conversion
 * de zona horaria solo existen en MySQL: H2 o un mock no demuestran nada de eso.
 * La cuenta se inserta con SQL solo como fixture: el modulo de cuentas no esta en
 * develop y este test no lo reemplaza.</p>
 *
 * <p>El contenedor MySQL es compartido: despues de cada test se borran los asientos y
 * las cuentas que creo ese test, para no dejar datos que bloqueen la limpieza de otros
 * tests (la FK RESTRICT de lives_ledgers impide borrar una cuenta con asientos). Este
 * DELETE es exclusivo del fixture: la aplicacion nunca borra asientos.</p>
 */
class LivesLedgerPersistenceIntegrationTest extends AbstractMySqlIntegrationTest {

    private static final String USER = "3f1c2b7a-9d4e-4c61-8a2b-5e6f7a8b9c0d";
    private static final ZoneOffset ARGENTINA = ZoneOffset.ofHours(-3);
    private static final DateTimeFormatter MYSQL_DATETIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSSSSS");

    @Autowired
    private LivesLedgerRepository repository;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private EntityManager entityManager;

    private final List<UUID> createdAccounts = new ArrayList<>();

    // ------------------------------------------------------------------ fixtures

    @AfterEach
    void deleteCreatedData() {
        for (UUID account : createdAccounts) {
            // Primero las reversiones: la FK reversion_of_id apunta a la misma tabla.
            LedgerCleanup.delete(jdbcTemplate, "DELETE FROM lives_ledgers WHERE account_id = ? AND reversion_of_id IS NOT NULL",
                    account.toString());
        }
        for (UUID account : createdAccounts) {
            LedgerCleanup.delete(jdbcTemplate, "DELETE FROM lives_ledgers WHERE account_id = ?", account.toString());
        }
        for (UUID account : createdAccounts) {
            jdbcTemplate.update("DELETE FROM student_accounts WHERE id = ?", account.toString());
        }
        createdAccounts.clear();
    }

    private UUID newAccount() {
        UUID accountId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO student_accounts (id, organization_id, student_id, course_cohort_id, enrollment_id,"
                        + " created_user, last_updated_user) VALUES (?, '" + TestOrganizations.TEST_ORGANIZATION_ID + "', ?, ?, ?, ?, ?)",
                accountId.toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), USER, USER);
        createdAccounts.add(accountId);
        return accountId;
    }

    private void insert(LivesLedgerEntryEntity entry) {
        transactionTemplate.executeWithoutResult(status -> repository.insert(entry));
    }

    /**
     * Insercion nativa para fijar la fecha o armar reversiones, que el modulo no crea (Fase 2).
     * La fecha va como Timestamp del instante: el driver la guarda en UTC (sesion en UTC por
     * MysqlConnectionConfig), igual que Hibernate.
     */
    private UUID insertNative(UUID accountId, int quantity, int livesAfter, LifeMovementType type,
                              String reference, UUID reversionOf, ZonedDateTime created) {
        UUID id = UUID.randomUUID();
        boolean reversal = type == LifeMovementType.LIFE_REVERSAL;
        Timestamp at = Timestamp.from(created.toInstant());
        jdbcTemplate.update("INSERT INTO lives_ledgers (id, account_id, quantity, lives_after, movement_type,"
                        + " source_reference_id, reversion_of_id, performed_by_actor_id, performed_by_actor_role,"
                        + " created_datetime, created_user, last_updated_datetime, last_updated_user)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id.toString(), accountId.toString(), quantity, livesAfter, type.name(), reference,
                reversionOf == null ? null : reversionOf.toString(),
                reversal ? USER : null, reversal ? "ADMIN" : null,
                at, USER, at, USER);
        return id;
    }

    private int countEntries(UUID accountId) {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM lives_ledgers WHERE account_id = ?",
                Integer.class, accountId.toString());
        return count == null ? 0 : count;
    }

    private static ZonedDateTime utc(int day, int hour) {
        return ZonedDateTime.of(2026, 9, day, hour, 0, 0, 0, ZoneOffset.UTC);
    }

    // ------------------------------------------------------------------ insercion y lectura

    @Test
    @DisplayName("A.1/A.7 - guarda enteros exactos, incluido el asiento cero, con su fecha")
    void persistsExactIntegersAndZeroEntries() {
        UUID account = newAccount();
        LivesLedgerEntryEntity zero = LivesLedgerEntryEntity.purchaseCredit(account, 0, 3, "ord-2201", USER);

        insert(zero);

        LivesLedgerEntryEntity read = repository.findByIdAndAccountId(zero.getId(), account).orElseThrow();
        assertAll(
                () -> assertEquals(0, read.getQuantity(), "el asiento cero se guarda tal cual"),
                () -> assertEquals(3, read.getLivesAfter(), "livesAfter exacto"),
                () -> assertEquals(LifeMovementType.LIFE_PURCHASE_CREDIT, read.getMovementType(), "tipo"),
                () -> assertEquals("ord-2201", read.getSourceReferenceId(), "referencia"),
                () -> assertNotNull(read.getCreatedDatetime(), "created_datetime siempre presente"),
                () -> assertEquals(read.getCreatedDatetime(), read.getLastUpdatedDatetime(),
                        "un asiento nunca se actualiza"),
                () -> assertTrue(read.getIsActive(), "is_active siempre true"));
    }

    @Test
    @DisplayName("el historial expone createdDatetime en UTC, igual a lo guardado en la base")
    void exposesCreatedDatetimeInUtc() {
        UUID account = newAccount();
        LivesLedgerEntryEntity entry = LivesLedgerEntryEntity.initialCredit(account, 3, "enr-1", USER);
        insert(entry);

        LivesLedgerEntryView view = repository.findAccountPage(account, null, null, 0, 20).get(0);
        String stored = jdbcTemplate.queryForObject(
                "SELECT DATE_FORMAT(created_datetime, '%Y-%m-%d %H:%i:%s.%f') FROM lives_ledgers WHERE id = ?",
                String.class, entry.getId().toString());

        assertAll(
                () -> assertEquals(ZoneOffset.UTC, view.createdDatetime().getZone(), "sale en UTC"),
                () -> assertEquals(stored, view.createdDatetime().format(MYSQL_DATETIME),
                        "la base guarda UTC y la vista devuelve exactamente ese instante"),
                () -> assertTrue(Duration.between(view.createdDatetime(), ZonedDateTime.now(ZoneOffset.UTC))
                        .abs().toMinutes() < 1, "es el instante actual, no uno corrido por zona horaria"));
    }

    @Test
    @DisplayName("un asiento solo se encuentra dentro de su propia cuenta")
    void findsEntriesOnlyInsideTheirAccount() {
        UUID account = newAccount();
        UUID otherAccount = newAccount();
        LivesLedgerEntryEntity entry = LivesLedgerEntryEntity.challengeDeduct(account, 2, "chl-450", null, USER);
        insert(entry);

        assertAll(
                () -> assertTrue(repository.findByIdAndAccountId(entry.getId(), account).isPresent(),
                        "visible en su cuenta"),
                () -> assertTrue(repository.findByIdAndAccountId(entry.getId(), otherAccount).isEmpty(),
                        "invisible desde otra cuenta"));
    }

    @Test
    @DisplayName("A.3 - la FK impide un asiento sin cuenta")
    void rejectsEntryWithoutAccount() {
        LivesLedgerEntryEntity orphan = LivesLedgerEntryEntity.initialCredit(UUID.randomUUID(), 3, "enr-1", USER);

        assertThrows(DataIntegrityViolationException.class, () -> insert(orphan),
                "account_id debe existir en student_accounts");
    }

    @Test
    @DisplayName("insertar fuera de una transaccion de escritura falla explicitamente")
    void refusesToInsertOutsideAWriteTransaction() {
        UUID account = newAccount();
        TransactionTemplate readOnly = new TransactionTemplate(transactionManager);
        readOnly.setReadOnly(true);

        assertAll(
                () -> assertThrows(IllegalTransactionStateException.class,
                        () -> repository.insert(LivesLedgerEntryEntity.initialCredit(account, 3, "enr-1", USER)),
                        "sin transaccion no hay atomicidad con cuenta y outbox"),
                () -> assertThrows(IllegalTransactionStateException.class,
                        () -> readOnly.executeWithoutResult(status -> repository.insert(
                                LivesLedgerEntryEntity.initialCredit(account, 3, "enr-1", USER))),
                        "una transaccion de solo lectura tampoco sirve"),
                () -> assertEquals(0, countEntries(account), "no quedo nada escrito"));
    }

    @Test
    @DisplayName("si el llamador hace rollback, el asiento no queda")
    void callerRollbackDiscardsTheEntry() {
        UUID account = newAccount();

        transactionTemplate.executeWithoutResult(status -> {
            repository.insert(LivesLedgerEntryEntity.initialCredit(account, 3, "enr-1", USER));
            status.setRollbackOnly();
        });

        assertEquals(0, countEntries(account), "el asiento sigue la suerte de la transaccion del llamador");
    }

    // ------------------------------------------------------------------ restricciones

    @Test
    @DisplayName("una cuenta tiene un solo INITIAL_CREDIT, pero puede tener varias compras y perdidas")
    void allowsOnlyOneInitialCreditPerAccount() {
        UUID account = newAccount();
        UUID otherAccount = newAccount();
        insert(LivesLedgerEntryEntity.initialCredit(account, 3, "enr-1", USER));

        assertThrows(DataIntegrityViolationException.class,
                () -> insert(LivesLedgerEntryEntity.initialCredit(account, 3, "enr-2", USER)),
                "el indice unico impide una segunda inicializacion");

        insert(LivesLedgerEntryEntity.initialCredit(otherAccount, 3, "enr-3", USER));
        insert(LivesLedgerEntryEntity.purchaseCredit(account, 0, 3, "ord-1", USER));
        insert(LivesLedgerEntryEntity.purchaseCredit(account, 0, 3, "ord-2", USER));
        insert(LivesLedgerEntryEntity.challengeDeduct(account, 2, "chl-1", null, USER));
        insert(LivesLedgerEntryEntity.challengeDeduct(account, 1, "chl-2", null, USER));

        assertAll(
                () -> assertEquals(5, countEntries(account), "1 inicial + 2 compras + 2 perdidas"),
                () -> assertTrue(repository.existsInitialCredit(account), "la cuenta ya fue inicializada"),
                () -> assertTrue(repository.existsInitialCredit(otherAccount), "otra cuenta tiene el suyo"));
    }

    @Test
    @DisplayName("existsInitialCredit es false para una cuenta sin asiento inicial")
    void reportsMissingInitialCredit() {
        UUID account = newAccount();
        insert(LivesLedgerEntryEntity.purchaseCredit(account, 1, 1, "ord-1", USER));

        assertFalse(repository.existsInitialCredit(account), "una compra no es una inicializacion");
    }

    @Test
    @DisplayName("A.4/A.5/A.6 - FK y unicidad de reversion_of_id; original y reversion comparten referencia")
    void enforcesReversalLinkConstraints() {
        UUID account = newAccount();
        ZonedDateTime now = ZonedDateTime.now(ZoneOffset.UTC);
        UUID original = insertNative(account, -1, 2, LifeMovementType.CHALLENGE_DEDUCT, "chl-450", null, now);

        assertThrows(DataAccessException.class,
                () -> insertNative(account, 1, 3, LifeMovementType.LIFE_REVERSAL, "chl-450", UUID.randomUUID(), now),
                "reversion_of_id debe apuntar a un asiento existente");

        insertNative(account, 1, 3, LifeMovementType.LIFE_REVERSAL, "chl-450", original, now);

        assertThrows(DataAccessException.class,
                () -> insertNative(account, 1, 3, LifeMovementType.LIFE_REVERSAL, "chl-450", original, now),
                "un asiento no se revierte dos veces");
        assertEquals(2, countEntries(account), "original + una sola reversion, con la misma referencia");
    }

    @Test
    @DisplayName("reversion_of_id solo en LIFE_REVERSAL; una reversion sin original se admite una vez por intento")
    void tiesReversionOfIdToReversalType() {
        UUID account = newAccount();
        ZonedDateTime now = ZonedDateTime.now(ZoneOffset.UTC);
        UUID original = insertNative(account, -1, 2, LifeMovementType.CHALLENGE_DEDUCT, "chl-1", null, now);

        assertAll(
                () -> insertNative(account, 1, 3, LifeMovementType.LIFE_REVERSAL, "chl-1", null, now),
                () -> assertThrows(DataAccessException.class,
                        () -> insertNative(account, 1, 3, LifeMovementType.LIFE_REVERSAL, "chl-1", null, now),
                        "la reversion sin original no se repite para el mismo intento"),
                () -> assertThrows(DataAccessException.class,
                        () -> insertNative(account, -1, 1, LifeMovementType.CHALLENGE_DEDUCT, "chl-1", original, now),
                        "un asiento comun no puede presentarse como reversion"),
                () -> assertEquals(2, countEntries(account), "el original y la reversion sin original"));
    }

    @Test
    @DisplayName("A.8 - la base rechaza un signo incoherente con el tipo, aunque llegue por SQL nativo")
    void databaseRejectsQuantitySignIncompatibleWithType() {
        UUID account = newAccount();
        ZonedDateTime now = ZonedDateTime.now(ZoneOffset.UTC);

        assertAll(
                () -> assertThrows(DataAccessException.class,
                        () -> insertNative(account, 1, 3, LifeMovementType.CHALLENGE_DEDUCT, "chl-1", null, now),
                        "una perdida siempre es -1"),
                () -> assertThrows(DataAccessException.class,
                        () -> insertNative(account, 2, 2, LifeMovementType.CHALLENGE_RECOVERY_CREDIT, "chl-2", null, now),
                        "una recuperacion siempre es +1"),
                () -> assertThrows(DataAccessException.class,
                        () -> insertNative(account, -1, 1, LifeMovementType.LIFE_PURCHASE_CREDIT, "ord-1", null, now),
                        "una compra nunca es un debito"),
                () -> assertThrows(DataAccessException.class,
                        () -> insertNative(account, -3, 0, LifeMovementType.INITIAL_CREDIT, "enr-1", null, now),
                        "el asiento inicial nunca es negativo"),
                () -> assertEquals(0, countEntries(account), "ninguno quedo guardado"));

        insertNative(account, 0, 0, LifeMovementType.INITIAL_CREDIT, "enr-1", null, now);
        insertNative(account, 0, 0, LifeMovementType.LIFE_PURCHASE_CREDIT, "ord-1", null, now);
        insertNative(account, 1, 1, LifeMovementType.CHALLENGE_RECOVERY_CREDIT, "chl-2", null, now);
        insertNative(account, -1, 0, LifeMovementType.CHALLENGE_DEDUCT, "chl-3", null, now);
        assertEquals(4, countEntries(account), "los signos validos de cada tipo, incluido cero, se aceptan");
    }

    @Test
    @DisplayName("INITIAL_CREDIT parte de cero: quantity tiene que ser igual a lives_after")
    void databaseRejectsInitialCreditNotStartingFromZero() {
        UUID account = newAccount();

        assertThrows(DataAccessException.class,
                () -> insertNative(account, 2, 3, LifeMovementType.INITIAL_CREDIT, "enr-1", null,
                        ZonedDateTime.now(ZoneOffset.UTC)),
                "el cambio aplicado desde cero es igual al resultado");
        assertEquals(0, countEntries(account), "no quedo guardado");
    }

    // ------------------------------------------------------------------ inmutabilidad

    @Test
    @DisplayName("A.9 - la entidad es inmutable: un cambio en memoria nunca llega a la base")
    void entityChangesAreNeverWritten() throws ReflectiveOperationException {
        UUID account = newAccount();
        LivesLedgerEntryEntity entry = LivesLedgerEntryEntity.initialCredit(account, 3, "enr-1", USER);
        insert(entry);
        Field quantity = LivesLedgerEntryEntity.class.getDeclaredField("quantity");
        quantity.setAccessible(true);

        transactionTemplate.executeWithoutResult(status -> {
            LivesLedgerEntryEntity managed = entityManager.find(LivesLedgerEntryEntity.class, entry.getId());
            try {
                quantity.setInt(managed, 99);
            } catch (IllegalAccessException unexpected) {
                throw new IllegalStateException(unexpected);
            }
            entityManager.flush();
        });

        Integer stored = jdbcTemplate.queryForObject("SELECT quantity FROM lives_ledgers WHERE id = ?",
                Integer.class, entry.getId().toString());
        assertEquals(3, stored, "@Immutable: Hibernate no emite UPDATE sobre un asiento");
    }

    @Test
    @DisplayName("A.9 - el repositorio no expone update, delete ni save")
    void repositoryExposesNoMutation() {
        List<String> methods = Arrays.stream(LivesLedgerRepository.class.getMethods()).map(Method::getName).toList();

        assertTrue(methods.stream().noneMatch(name -> name.startsWith("update") || name.startsWith("delete")
                        || name.startsWith("save") || name.startsWith("merge") || name.startsWith("remove")),
                "solo insert y lecturas: " + methods);
    }

    // ------------------------------------------------------------------ historial

    @Test
    @DisplayName("historial: orden fijo por fecha e id descendente, paginado y acotado a la cuenta")
    void pagesHistoryInFixedOrder() {
        UUID account = newAccount();
        UUID otherAccount = newAccount();
        UUID oldest = insertNative(account, 3, 3, LifeMovementType.INITIAL_CREDIT, "enr-1", null, utc(1, 10));
        UUID tieA = insertNative(account, -1, 2, LifeMovementType.CHALLENGE_DEDUCT, "chl-1", null, utc(1, 11));
        UUID tieB = insertNative(account, 0, 2, LifeMovementType.LIFE_PURCHASE_CREDIT, "ord-1", null, utc(1, 11));
        UUID newest = insertNative(account, -1, 1, LifeMovementType.CHALLENGE_DEDUCT, "chl-2", null, utc(1, 12));
        insertNative(otherAccount, 3, 3, LifeMovementType.INITIAL_CREDIT, "enr-2", null, utc(1, 13));

        List<UUID> firstPage = ids(repository.findAccountPage(account, null, null, 0, 3));
        List<UUID> secondPage = ids(repository.findAccountPage(account, null, null, 1, 3));

        UUID tieFirst = tieA.toString().compareTo(tieB.toString()) > 0 ? tieA : tieB;
        UUID tieSecond = tieFirst.equals(tieA) ? tieB : tieA;
        assertAll(
                () -> assertEquals(List.of(newest, tieFirst, tieSecond), firstPage, "fecha desc, empate por id desc"),
                () -> assertEquals(List.of(oldest), secondPage, "la segunda pagina trae el resto"),
                () -> assertEquals(4, repository.countAccountEntries(account, null, null),
                        "el conteo no mezcla la otra cuenta"));
    }

    @Test
    @DisplayName("historial: from inclusivo, to exclusivo, igual en pagina y conteo, en cualquier zona")
    void filtersHistoryWindow() {
        UUID account = newAccount();
        insertNative(account, 3, 3, LifeMovementType.INITIAL_CREDIT, "enr-1", null, utc(2, 10));
        UUID inside = insertNative(account, -1, 2, LifeMovementType.CHALLENGE_DEDUCT, "chl-1", null, utc(2, 11));
        insertNative(account, -1, 1, LifeMovementType.CHALLENGE_DEDUCT, "chl-2", null, utc(2, 12));

        ZonedDateTime from = utc(2, 11);
        ZonedDateTime to = utc(2, 12);
        ZonedDateTime fromInArgentina = from.withZoneSameInstant(ARGENTINA);
        ZonedDateTime toInArgentina = to.withZoneSameInstant(ARGENTINA);

        assertAll(
                () -> assertEquals(List.of(inside), ids(repository.findAccountPage(account, from, to, 0, 20)),
                        "solo entra la fila de la ventana [from, to)"),
                () -> assertEquals(1, repository.countAccountEntries(account, from, to), "mismo criterio en el conteo"),
                () -> assertEquals(List.of(inside),
                        ids(repository.findAccountPage(account, fromInArgentina, toInArgentina, 0, 20)),
                        "la misma ventana expresada en -03:00 filtra el mismo instante"));
    }

    @Test
    @DisplayName("A.69 - reversedByEntryId se conserva aunque la reversion quede fuera de la ventana")
    void keepsReversalLinkOutsideTheWindow() {
        UUID account = newAccount();
        UUID original = insertNative(account, -1, 2, LifeMovementType.CHALLENGE_DEDUCT, "chl-9", null, utc(3, 10));
        UUID reversal = insertNative(account, 1, 3, LifeMovementType.LIFE_REVERSAL, "chl-9", original, utc(4, 10));

        List<LivesLedgerEntryView> page = repository.findAccountPage(account, utc(3, 10), utc(3, 11), 0, 20);

        assertAll(
                () -> assertEquals(1, page.size(), "la reversion no entra en la ventana"),
                () -> assertEquals(reversal, page.get(0).reversedByEntryId(), "pero la relacion sigue visible"),
                () -> assertNull(page.get(0).reversionOfId(), "el original no es una reversion"));
    }

    @Test
    @DisplayName("historial: una reversion de otra cuenta no se puede asentar y nunca aparece como reversedByEntryId")
    void ignoresReversalsFromOtherAccounts() {
        UUID account = newAccount();
        UUID otherAccount = newAccount();
        UUID original = insertNative(account, -1, 2, LifeMovementType.CHALLENGE_DEDUCT, "chl-7", null, utc(5, 10));
        // La base rechaza el enlace cruzado (trg_lives_ledgers_bi, V20261117184244), asi que esta
        // regla vive en el trigger. El filtro por cuenta de la consulta queda solo para filas
        // guardadas antes de la migracion, y ningun test lo puede armar: MySQL no deja apagar un
        // trigger para una sola conexion.
        DataIntegrityViolationException crossLink = assertThrows(DataIntegrityViolationException.class,
                () -> insertNative(otherAccount, 1, 1, LifeMovementType.LIFE_REVERSAL, "chl-7", original, utc(5, 11)));
        assertTrue(String.valueOf(crossLink.getMessage()).contains("same account"), crossLink.getMessage());

        List<LivesLedgerEntryView> page = repository.findAccountPage(account, null, null, 0, 20);

        assertAll(
                () -> assertEquals(1, page.size(), "solo el asiento propio"),
                () -> assertNull(page.get(0).reversedByEntryId(), "no se expone un id de otra cuenta"));
    }

    @Test
    @DisplayName("historial: rechaza cuenta nula, pagina, tamano y ventana invalidos")
    void rejectsInvalidReads() {
        UUID account = newAccount();
        ZonedDateTime now = ZonedDateTime.now(ZoneOffset.UTC);
        int tooBig = JpaLivesLedgerRepository.MAX_PAGE_SIZE + 1;

        assertAll(
                () -> assertThrows(InvalidDataAccessApiUsageException.class,
                        () -> repository.findAccountPage(null, null, null, 0, 20), "cuenta nula en la pagina"),
                () -> assertThrows(InvalidDataAccessApiUsageException.class,
                        () -> repository.countAccountEntries(null, null, null), "cuenta nula en el conteo"),
                () -> assertThrows(InvalidDataAccessApiUsageException.class,
                        () -> repository.findByIdAndAccountId(UUID.randomUUID(), null), "cuenta nula en el detalle"),
                () -> assertThrows(InvalidDataAccessApiUsageException.class,
                        () -> repository.existsInitialCredit(null), "cuenta nula en la inicializacion"),
                () -> assertThrows(InvalidDataAccessApiUsageException.class,
                        () -> repository.findAccountPage(account, null, null, -1, 20), "pagina negativa"),
                () -> assertThrows(InvalidDataAccessApiUsageException.class,
                        () -> repository.findAccountPage(account, null, null, 0, 0), "tamano cero"),
                () -> assertThrows(InvalidDataAccessApiUsageException.class,
                        () -> repository.findAccountPage(account, null, null, 0, tooBig), "tamano sobre el maximo"),
                // B14: una pagina mas alla de cualquier fila es una pagina vacia, como en monedas.
                () -> assertEquals(List.of(),
                        repository.findAccountPage(account, null, null, Integer.MAX_VALUE, 20),
                        "desplazamiento fuera de rango"),
                () -> assertThrows(InvalidDataAccessApiUsageException.class,
                        () -> repository.countAccountEntries(account, now, now.minusDays(1)), "ventana invertida"));
    }

    private static List<UUID> ids(List<LivesLedgerEntryView> page) {
        return page.stream().map(LivesLedgerEntryView::id).toList();
    }
}
