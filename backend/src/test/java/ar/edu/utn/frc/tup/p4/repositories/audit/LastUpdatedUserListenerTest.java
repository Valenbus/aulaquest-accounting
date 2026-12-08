package ar.edu.utn.frc.tup.p4.repositories.audit;

import ar.edu.utn.frc.tup.p4.entity.audit.UpdateAttributed;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Who LastUpdatedUserListener writes in last_updated_user (plan 8, B25). */
class LastUpdatedUserListenerTest {

    private final LastUpdatedUserListener listener = new LastUpdatedUserListener();

    @AfterEach
    void clearIdentity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("Una persona autenticada queda como autora del cambio")
    void aPersonIsTheAuthor() {
        String admin = UUID.randomUUID().toString();
        authenticate(admin, "ROLE_ADMIN");

        assertThat(updatedBy()).isEqualTo(admin);
    }

    @Test
    @DisplayName("Sin identidad el autor es el usuario de sistema")
    void withoutIdentityItIsTheSystem() {
        assertThat(updatedBy()).isEqualTo(SystemActor.SYSTEM_USER_ID);
    }

    @Test
    @DisplayName("Un servicio no es una persona: el autor es el usuario de sistema")
    void aServiceIsTheSystem() {
        authenticate("market-service", "ROLE_MS");

        assertThat(updatedBy()).isEqualTo(SystemActor.SYSTEM_USER_ID);
    }

    @Test
    @DisplayName("Un servicio con un id con forma de UUID tampoco es una persona")
    void aServiceWithAUuidIdIsStillTheSystem() {
        authenticate(UUID.randomUUID().toString(), "ROLE_MS");

        assertThat(updatedBy()).isEqualTo(SystemActor.SYSTEM_USER_ID);
    }

    @Test
    @DisplayName("Un sujeto que no es UUID no entra en la columna: el autor es el usuario de sistema")
    void aSubjectThatIsNotAUuidIsTheSystem() {
        authenticate("not-a-uuid", "ROLE_ADMIN");

        assertThat(updatedBy()).isEqualTo(SystemActor.SYSTEM_USER_ID);
    }

    @Test
    @DisplayName("Un pedido anonimo es el usuario de sistema")
    void anAnonymousRequestIsTheSystem() {
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken("key",
                UUID.randomUUID().toString(), AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));

        assertThat(updatedBy()).isEqualTo(SystemActor.SYSTEM_USER_ID);
    }

    @Test
    @DisplayName("Una entidad que no lleva autor no se toca")
    void otherEntitiesAreIgnored() {
        authenticate(UUID.randomUUID().toString(), "ROLE_ADMIN");

        listener.beforeUpdate(new Object());
    }

    private String updatedBy() {
        Recorder entity = new Recorder();
        listener.beforeUpdate(entity);
        return entity.userId;
    }

    private static void authenticate(String subject, String authority) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(subject, null,
                AuthorityUtils.createAuthorityList(authority)));
    }

    private static final class Recorder implements UpdateAttributed {
        private String userId;

        @Override
        public void markUpdatedBy(String user) {
            this.userId = user;
        }
    }
}
