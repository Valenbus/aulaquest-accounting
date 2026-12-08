package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.support.ReadCommittedStatementInspector;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Prueba con un contexto real que el inspector de READ COMMITTED esta conectado (#586). */
@SpringJUnitConfig(AccountPersistenceConfiguration.class)
class ReadCommittedInspectorContextTest {

    private static final String FLOW = "ar.edu.utn.frc.tup.p4.services.impl.accounts."
            + "CohortArchiveControlService.accept";

    @Autowired
    private EntityManager entityManager;
    @Autowired
    private PlatformTransactionManager transactions;

    @Test
    @DisplayName("Un FOR UPDATE en el aislamiento por defecto queda anotado en un contexto real")
    void aLockInTheDefaultIsolationIsNoted() {
        TransactionTemplate template = new TransactionTemplate(transactions);
        template.setName(FLOW);
        template.executeWithoutResult(status -> entityManager.createNativeQuery(
                "select id from student_accounts where id = 'none' for update").getResultList());
        assertTrue(ReadCommittedStatementInspector.drain().stream().anyMatch(line -> line.startsWith(FLOW)),
                "The inspector is not wired into this EntityManagerFactory");
    }
}
