package ar.edu.utn.frc.tup.p4.support;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ReadCommittedStatementInspectorTest {

    private static final String LOCK = "select a.id from student_accounts a where a.id = ? for update";
    private static final String MAIN_FLOW = "ar.edu.utn.frc.tup.p4.services.impl.accounts."
            + "CohortArchiveControlService.accept";

    private final ReadCommittedStatementInspector inspector = new ReadCommittedStatementInspector();

    @BeforeEach
    void clean() {
        ReadCommittedStatementInspector.drain();
        TransactionSynchronizationManager.setActualTransactionActive(true);
    }

    @AfterEach
    void reset() {
        TransactionSynchronizationManager.setCurrentTransactionName(null);
        TransactionSynchronizationManager.setCurrentTransactionIsolationLevel(null);
        TransactionSynchronizationManager.setActualTransactionActive(false);
        ReadCommittedStatementInspector.drain();
    }

    @Test
    @DisplayName("Un lock en una transaccion de produccion sin aislamiento se anota")
    void notesALockInTheDefaultIsolation() {
        TransactionSynchronizationManager.setCurrentTransactionName(MAIN_FLOW);
        assertEquals(LOCK, inspector.inspect(LOCK));
        assertTrue(ReadCommittedStatementInspector.drain().stream().anyMatch(line -> line.startsWith(MAIN_FLOW)));
    }

    @Test
    @DisplayName("Un lock en READ COMMITTED no se anota")
    void ignoresReadCommitted() {
        TransactionSynchronizationManager.setCurrentTransactionName(MAIN_FLOW);
        TransactionSynchronizationManager.setCurrentTransactionIsolationLevel(
                TransactionDefinition.ISOLATION_READ_COMMITTED);
        inspector.inspect(LOCK);
        assertTrue(ReadCommittedStatementInspector.drain().isEmpty());
    }

    @Test
    @DisplayName("Una transaccion que abre un test no se anota")
    void ignoresATransactionOpenedByATest() {
        TransactionSynchronizationManager.setCurrentTransactionName(getClass().getName() + ".aTestMethod");
        inspector.inspect(LOCK);
        assertTrue(ReadCommittedStatementInspector.drain().isEmpty());
    }

    @Test
    @DisplayName("Un TransactionTemplate que abre un test no se anota, aunque use executeWithoutResult")
    void ignoresATemplateOpenedByATest() {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        TransactionTemplate template = new TransactionTemplate(manager);
        template.executeWithoutResult(status -> inspector.inspect(LOCK));
        template.execute(status -> inspector.inspect(LOCK));
        assertTrue(ReadCommittedStatementInspector.drain().isEmpty());
    }

    @Test
    @DisplayName("Una excepcion vieja, de una clase que ya no existe, hace fallar el test")
    void exceptionsAreNotStale() {
        for (String entry : ReadCommittedStatementInspector.EXCEPTIONS.keySet()) {
            String type = entry.contains(" ") ? entry.substring(0, entry.indexOf(' ')) : entry;
            String owner = type.substring(0, type.lastIndexOf('.'));
            assertTrue(classExists(type) || classExists(owner), "Stale exception: " + entry);
        }
    }

    private static boolean classExists(String name) {
        try {
            Class.forName(name, false, ReadCommittedStatementInspector.class.getClassLoader());
            return true;
        } catch (ReflectiveOperationException | LinkageError e) {
            return false;
        }
    }

    @Test
    @DisplayName("Una consulta sin FOR UPDATE no se anota")
    void ignoresAPlainSelect() {
        TransactionSynchronizationManager.setCurrentTransactionName(MAIN_FLOW);
        inspector.inspect("select a.id from student_accounts a");
        assertTrue(ReadCommittedStatementInspector.drain().isEmpty());
    }
}
