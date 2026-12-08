package ar.edu.utn.frc.tup.archfixtures.accounts;

import ar.edu.utn.frc.tup.p4.entity.accounts.StudentAccountEntity;

import java.math.BigDecimal;

/** Una clase que mueve el saldo de la cuenta con su operacion de dominio. */
public class FixtureBalanceMover {

    public void credit(StudentAccountEntity account, BigDecimal amount) {
        account.moveBalance(amount);
    }
}
