package ar.edu.utn.frc.tup.p4.configs;

import java.util.Map;
import java.util.Set;

// Los nombres de rol de la plataforma son los del enum Role de users-service y
// viajan en ingles en X-User-Roles; no son nombres de dominio de Accounting. El
// Gateway todavia puede mandar ALUMNO o PROFESOR: los dos puntos de entrada
// (GatewayIdentityFilter y la politica legacy de AuthzConfig) los traducen con
// canonical, asi que todo lo que lee los roles despues solo ve los de aca.
// Los roles de membresia que contesta Cursos y el actor_role de los eventos de
// Motor son otros contratos, aunque se escriban igual: no salen de esta clase.
/** Names of the platform roles, as the Gateway propagates them. */
public final class PlatformRoles {

    /** A student. */
    public static final String STUDENT = "STUDENT";
    /** A professor. */
    public static final String PROFESSOR = "PROFESSOR";
    /** An administrator of an organization. */
    public static final String ADMIN = "ADMIN";
    /** A manager of an organization. */
    public static final String GESTOR = "GESTOR";
    /** Internal service identity, from the MS scope; never a person. */
    public static final String MS = "MS";
    /** Prefix of a role turned into a Spring Security authority. */
    public static final String AUTHORITY_PREFIX = "ROLE_";

    /** The roles of a person on the platform: the Role enum of users-service. */
    public static final Set<String> PERSON_ROLES = Set.of(STUDENT, PROFESSOR, ADMIN, GESTOR);

    /** Spanish names the Gateway may still send, with the role they stand for. */
    private static final Map<String, String> SPANISH_ALIASES = Map.of("ALUMNO", STUDENT, "PROFESOR", PROFESSOR);

    private PlatformRoles() {
    }

    /**
     * The platform name of a role the Gateway sent: a Spanish alias becomes its
     * role and any other name stays as it is. It neither trims nor changes the
     * case: each entry point keeps its own rule for that.
     * @param role role as it arrived, may be null
     * @return the platform name, or the same value when it is not an alias
     */
    public static String canonical(String role) {
        return role == null ? null : SPANISH_ALIASES.getOrDefault(role, role);
    }

    /**
     * The Spring Security authority of a role.
     * @param role platform name of the role
     * @return the authority, such as ROLE_STUDENT
     */
    public static String authority(String role) {
        return AUTHORITY_PREFIX + role;
    }
}
