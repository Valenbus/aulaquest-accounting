package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.controllers.coinholds.CoinHoldAccountController;
import ar.edu.utn.frc.tup.p4.controllers.coinholds.CoinHoldQueryController;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldQueryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** With app.holds.queries.enabled off (the test default) the hold routes and their use case do not exist. */
@SpringBootTest
class CoinHoldQueryFlagOffTest {

    @Autowired
    private ApplicationContext context;

    @Test
    void noCoinHoldQueryBeanExistsWhileTheFlagIsOff() {
        assertTrue(context.getBeansOfType(CoinHoldQueryController.class).isEmpty());
        assertTrue(context.getBeansOfType(CoinHoldAccountController.class).isEmpty());
        assertTrue(context.getBeansOfType(CoinHoldQueryService.class).isEmpty());
    }
}
