package ar.edu.utn.frc.tup.p4.services.audit;

import ar.edu.utn.frc.tup.p4.configs.PlatformRoles;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;

/**
 * Quien hizo la accion auditada.
 * @param type tipo de actor
 * @param id identificador del actor: X-User-Id, X-Service-Id, el producer del
 *     evento o el identificador de sistema
 * @param role rol con el que actuo (por ejemplo ADMIN), o null si no aplica
 */
public record AuditActor(Type type, String id, String role) {

    /** Rol de las rutas administrativas, como sale en la linea. */
    private static final String ADMIN_ROLE = PlatformRoles.ADMIN;

    /**
     * Valida que el actor tenga tipo e identificador.
     * @param type tipo de actor
     * @param id identificador no vacio
     * @param role rol, o null
     */
    public AuditActor {
        if (type == null) {
            throw new IllegalArgumentException("type is required");
        }
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("id is required");
        }
    }

    /**
     * Una persona, identificada por el X-User-Id que propaga el Gateway.
     * @param userId identificador de la persona
     * @param role rol con el que actuo, o null
     * @return el actor
     */
    public static AuditActor user(String userId, String role) {
        return new AuditActor(Type.USER, userId, role);
    }

    /**
     * Un ADMIN en una ruta administrativa. Todas las acciones de ADMIN se
     * auditan con este actor, desde el servicio que las resuelve.
     * @param userId X-User-Id del ADMIN, del proveedor de identidad del dominio
     * @return el actor, con rol ADMIN
     */
    public static AuditActor admin(String userId) {
        return user(userId, ADMIN_ROLE);
    }

    /**
     * Otro microservicio: el X-Service-Id de un pedido HTTP o el producer del
     * sobre de un evento de Kafka.
     * @param serviceId identificador del servicio
     * @return el actor
     */
    public static AuditActor service(String serviceId) {
        return new AuditActor(Type.SERVICE, serviceId, null);
    }

    /**
     * Accounting por su cuenta, sin nadie detras: un job programado.
     * @return el actor de sistema
     */
    public static AuditActor system() {
        return new AuditActor(Type.SYSTEM, SystemActor.systemUserId(), null);
    }

    /** Tipo de actor. */
    public enum Type {

        /** Una persona. */
        USER,

        /** Otro microservicio. */
        SERVICE,

        /** Accounting por su cuenta. */
        SYSTEM
    }
}
