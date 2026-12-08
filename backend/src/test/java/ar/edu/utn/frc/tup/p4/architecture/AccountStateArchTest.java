package ar.edu.utn.frc.tup.p4.architecture;

import ar.edu.utn.frc.tup.archfixtures.accounts.FixtureBalanceMover;
import ar.edu.utn.frc.tup.archfixtures.accounts.FixtureBalanceSetter;
import ar.edu.utn.frc.tup.p4.entity.accounts.StudentAccountEntity;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Los saldos y las vidas de una cuenta cambian solo con las operaciones de
 * dominio de StudentAccountEntity (moveBalance, reserveBalance, creditLives,
 * etc.), que controlan sus invariantes: el reservado nunca supera al total,
 * las vidas nunca son negativas (#517, PAT-01). Sus cinco setters quedan solo
 * para que los tests armen un estado inicial (support.AccountState).
 */
@AnalyzeClasses(packages = ArchitectureRules.BASE_PACKAGE, importOptions = {ImportOption.DoNotIncludeTests.class, ImportOption.DoNotIncludeJars.class})
class AccountStateArchTest {

    @ArchTest
    static final ArchRule ONLY_DOMAIN_OPERATIONS_CHANGE_BALANCES_AND_LIVES = noClasses()
            .that().doNotHaveFullyQualifiedName(StudentAccountEntity.class.getName())
            .should().callMethodWhere(ArchitectureRules.callTo(StudentAccountEntity.class, "setTotalBalance",
                    "setReservedBalance", "setCurrentLives", "setReservedLives", "setTotalLivesLost"))
            .because("a setter skips the invariants of the account; the balance moves with its ledger entry "
                    + "(LedgerWriteService.post) and the reservations with their hold (#517)");

    @Test
    @DisplayName("Una clase que usa un setter de saldo o de vidas de la cuenta no pasa")
    void rejectsASetterOfTheAccountState() {
        ArchitectureAssertions.assertViolates(ONLY_DOMAIN_OPERATIONS_CHANGE_BALANCES_AND_LIVES,
                FixtureBalanceSetter.class);
        ArchitectureAssertions.assertAccepts(ONLY_DOMAIN_OPERATIONS_CHANGE_BALANCES_AND_LIVES,
                FixtureBalanceMover.class);
    }
}
