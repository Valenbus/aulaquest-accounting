package ar.edu.utn.frc.tup.archfixtures.accounts;

import ar.edu.utn.frc.tup.p4.entity.accounts.StudentAccountEntity;

import java.math.BigDecimal;

/** Una clase que pisa el saldo de la cuenta con su setter. */
public class FixtureBalanceSetter {

    public void overwrite(StudentAccountEntity account, BigDecimal balance) {
        account.setTotalBalance(balance);
    }
}
