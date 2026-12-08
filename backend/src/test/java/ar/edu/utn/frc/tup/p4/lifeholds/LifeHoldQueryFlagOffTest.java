package ar.edu.utn.frc.tup.p4.lifeholds;

import ar.edu.utn.frc.tup.p4.controllers.lifeholds.LifeHoldQueryController;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldQueryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** With app.lifeholds.enabled off (the default) the lookup route and its use case do not exist. */
@SpringBootTest
class LifeHoldQueryFlagOffTest {

    @Autowired
    private ApplicationContext context;

    @Test
    void noLifeHoldQueryBeanExistsWhileTheFlagIsOff() {
        assertTrue(context.getBeansOfType(LifeHoldQueryController.class).isEmpty());
        assertTrue(context.getBeansOfType(LifeHoldQueryService.class).isEmpty());
    }
}
