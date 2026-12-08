package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.entity.accounts.StudentAccountEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import org.junit.jupiter.api.function.Executable;
import org.slf4j.event.Level;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A reservedBalance that does not cover a PENDING hold: the account writes the CRITICAL line
 * (counted by accounting.logs.critical with domain=accounts) and CoinHoldReserves adds the hold.
 */
final class UncoveredHoldLogs {

    private static final String RESERVES_LOGGER = "ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldReserves";

    private UncoveredHoldLogs() {
    }

    static void assertUncovered(Executable operation, CoinHoldEntity hold) {
        try (LogCapture account = LogCapture.start(StudentAccountEntity.class, Level.ERROR);
             LogCapture reserves = LogCapture.start(RESERVES_LOGGER, Level.ERROR)) {
            assertThrows(IllegalStateException.class, operation);

            List<String> critical = account.messages();
            assertEquals(1, critical.size(), critical.toString());
            assertTrue(critical.get(0).startsWith("CRITICAL: reservedBalance ")
                    && critical.get(0).contains("does not cover a reservation of " + hold.getAmount()), critical.get(0));
            List<String> named = reserves.messages();
            assertEquals(1, named.size(), named.toString());
            assertTrue(named.get(0).startsWith("PENDING coin hold " + hold.getId()), named.get(0));
        }
    }
}
