package ar.edu.utn.frc.tup.p4.repositories.accounts;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * The values of one account the student economy summary needs, read without a lock.
 * @param accountId the account
 * @param active whether the account is active
 * @param totalBalance coins now
 * @param reservedBalance coins held now
 * @param currentLives lives now
 */
public record StudentEconomyAccount(UUID accountId, boolean active, BigDecimal totalBalance,
                                    BigDecimal reservedBalance, int currentLives) {
}
