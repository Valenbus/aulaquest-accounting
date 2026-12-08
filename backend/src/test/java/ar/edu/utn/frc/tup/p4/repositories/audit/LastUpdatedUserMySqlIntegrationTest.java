package ar.edu.utn.frc.tup.p4.repositories.audit;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.AbstractDomainMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import ar.edu.utn.frc.tup.p4.support.StudentAccountFixtures;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * last_updated_user follows every update of an account and of an inventory
 * item, in the row and in its _audit mirror (plan 8, B25). Before the fix it
 * kept the creator forever. The flags are the ones of
 * InventoryItemFixturesIntegrationTest, so both share one Spring context.
 */
@TestPropertySource(properties = {
        "app.lifeholds.enabled=true",
        "app.lives.writer.enabled=true",
        "app.inventory.writer.enabled=true",
        "app.challenges.reservations.enabled=true"
})
class LastUpdatedUserMySqlIntegrationTest extends AbstractDomainMySqlIntegrationTest {

    private static final String LAST_ACCOUNT_AUDIT = "SELECT created_user, last_updated_user "
            + "FROM student_accounts_audit WHERE id = ? ORDER BY version DESC LIMIT 1";
    private static final String LAST_ITEM_AUDIT = "SELECT created_user, last_updated_user "
            + "FROM inventory_items_audit WHERE id = ? ORDER BY version DESC LIMIT 1";

    @Autowired
    private InventoryItemService items;

    @PersistenceContext
    private EntityManager entityManager;

    @AfterEach
    void clearIdentity() {
        SecurityContextHolder.clearContext();
    }

    @Override
    protected void deleteDomainData(UUID accountId) {
        InventoryItemFixtures.deleteItemsOf(jdbcTemplate, accountId);
    }

    @Test
    @DisplayName("El cambio de un ADMIN sobre una cuenta queda a su nombre en la fila y en el espejo")
    void anAdminChangeOnAnAccountIsAttributedToTheAdmin() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        String admin = UUID.randomUUID().toString();

        authenticate(admin, "ROLE_ADMIN");
        transactionTemplate.executeWithoutResult(status -> {
            var locked = accountAccess.lockById(account.accountId());
            entityOf(locked).setTotalBalance(new BigDecimal("10.00"));
            accountAccess.saveLocked(locked);
        });

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT created_user, last_updated_user FROM student_accounts WHERE id = ?",
                account.accountId().toString());
        assertThat(row.get("last_updated_user")).isEqualTo(admin);
        assertThat(row.get("created_user")).isEqualTo(StudentAccountFixtures.SYSTEM_USER);
        assertThat(jdbcTemplate.queryForMap(LAST_ACCOUNT_AUDIT, account.accountId().toString()))
                .isEqualTo(row);
    }

    @Test
    @DisplayName("Un cambio sin persona detras (consumer o job) queda a nombre del usuario de sistema")
    void aChangeWithNobodyBehindIsAttributedToTheSystem() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });

        transactionTemplate.executeWithoutResult(status -> {
            var locked = accountAccess.lockById(account.accountId());
            entityOf(locked).setCurrentLives(2);
            accountAccess.saveLocked(locked);
        });

        assertThat(jdbcTemplate.queryForObject("SELECT last_updated_user FROM student_accounts WHERE id = ?",
                String.class, account.accountId().toString())).isEqualTo(SystemActor.SYSTEM_USER_ID);
    }

    @Test
    @DisplayName("Equipar un item lo deja a nombre de quien lo equipo, sin cambiar su creador")
    void anItemChangeIsAttributedToThePerson() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        UUID itemId = InventoryItemFixtures.createAvailable(transactionTemplate, items, account.key(), "ord-b25");
        String creator = jdbcTemplate.queryForObject("SELECT created_user FROM inventory_items WHERE id = ?",
                String.class, itemId.toString());
        String student = account.key().studentId();

        authenticate(student, "ROLE_STUDENT");
        transactionTemplate.executeWithoutResult(status ->
                entityManager.find(InventoryItemEntity.class, itemId).equip(EquipmentRow.PRACTICAL));

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT created_user, last_updated_user FROM inventory_items WHERE id = ?", itemId.toString());
        assertThat(row.get("last_updated_user")).isEqualTo(student);
        assertThat(row.get("created_user")).isEqualTo(creator);
        assertThat(jdbcTemplate.queryForMap(LAST_ITEM_AUDIT, itemId.toString())).isEqualTo(row);
    }

    private static void authenticate(String subject, String authority) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(subject, null,
                AuthorityUtils.createAuthorityList(authority)));
    }
}
