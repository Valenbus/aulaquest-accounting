package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.controllers.inventory.InventoryQueryController;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryQueryServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.SecurityContextInventoryIdentityProvider;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * With the flag off (the default) the query side does not exist: no route, no use case, no
 * identity adapter. That is what lets the application start without the real account adapter.
 */
@SpringBootTest
class InventoryQueryFlagOffTest {

    @Autowired
    private ApplicationContext context;

    @Test
    void noInventoryQueryBeanExistsWhileTheFlagIsOff() {
        assertTrue(context.getBeansOfType(InventoryQueryController.class).isEmpty());
        assertTrue(context.getBeansOfType(InventoryQueryServiceImpl.class).isEmpty());
        assertTrue(context.getBeansOfType(SecurityContextInventoryIdentityProvider.class).isEmpty());
    }
}
