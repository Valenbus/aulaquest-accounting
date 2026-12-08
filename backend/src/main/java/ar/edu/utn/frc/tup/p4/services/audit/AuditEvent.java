package ar.edu.utn.frc.tup.p4.services.audit;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.Getter;

/**
 * Una accion auditada, lista para escribirse en accounting.audit. Los campos
 * fijos salen siempre y en el mismo orden; los detalles son propios de cada
 * accion y salen despues, en el orden en que se agregaron.
 */
@Getter
public final class AuditEvent {

    /** Forma de una accion: mayusculas, digitos y guion bajo. */
    private static final Pattern ACTION_FORMAT = Pattern.compile("[A-Z][A-Z0-9_]*");

    /** Forma de la clave de un detalle: un identificador en camelCase. */
    private static final Pattern DETAIL_KEY_FORMAT = Pattern.compile("[a-z][A-Za-z0-9]*");

    /** Claves de los campos fijos: un detalle no puede repetirlas. */
    private static final Set<String> FIXED_KEYS =
            Set.of("actorType", "actor", "role", "accountId", "reference", "result", "reason");

    /** Accion auditada. */
    private final String action;

    /** Quien la hizo. */
    private final AuditActor actor;

    /** Como termino. */
    private final AuditResult result;

    /** Cuenta afectada, o null. */
    private final Object accountId;

    /** Referencia de negocio (asiento, hold, orden, evento), o null. */
    private final Object reference;

    /** Codigo del motivo, o null. */
    private final Object reason;

    /** Detalles propios de la accion, en orden. */
    private final Map<String, Object> details;

    private AuditEvent(Builder builder) {
        this.action = builder.action;
        this.actor = builder.actor;
        this.result = builder.result;
        this.accountId = builder.account;
        this.reference = builder.target;
        this.reason = builder.reasonCode;
        this.details = Collections.unmodifiableMap(new LinkedHashMap<>(builder.details));
    }

    /**
     * Empieza a armar un evento con sus tres campos obligatorios.
     * @param action accion auditada, por ejemplo COINS_REVERSAL
     * @param actor quien la hizo
     * @param result como termino
     * @return el builder
     */
    public static Builder of(String action, AuditActor actor, AuditResult result) {
        if (action == null || !ACTION_FORMAT.matcher(action).matches()) {
            throw new IllegalArgumentException("action must be upper snake case: " + action);
        }
        if (actor == null || result == null) {
            throw new IllegalArgumentException("actor and result are required");
        }
        return new Builder(action, actor, result);
    }

    /** Arma un {@link AuditEvent}. */
    public static final class Builder {

        /** Accion auditada. */
        private final String action;

        /** Quien la hizo. */
        private final AuditActor actor;

        /** Como termino. */
        private final AuditResult result;

        /** Detalles propios de la accion, en orden. */
        private final Map<String, Object> details = new LinkedHashMap<>();

        /** Cuenta afectada, o null. */
        private Object account;

        /** Referencia de negocio, o null. */
        private Object target;

        /** Codigo del motivo, o null. */
        private Object reasonCode;

        private Builder(String auditedAction, AuditActor auditedActor, AuditResult auditedResult) {
            this.action = auditedAction;
            this.actor = auditedActor;
            this.result = auditedResult;
        }

        /**
         * Cuenta afectada (el id de student_accounts).
         * @param value la cuenta, o null si no hay o no se conoce
         * @return este builder
         */
        public Builder accountId(Object value) {
            this.account = value;
            return this;
        }

        /**
         * Referencia de negocio sobre la que se actuo: el asiento, el hold, la
         * orden o el evento.
         * @param value la referencia, o null
         * @return este builder
         */
        public Builder reference(Object value) {
            this.target = value;
            return this;
        }

        /**
         * Motivo del resultado. Es un codigo (un enum o una constante), nunca
         * texto libre: el texto libre puede traer datos personales.
         * @param value el codigo del motivo, o null
         * @return este builder
         */
        public Builder reason(Object value) {
            this.reasonCode = value;
            return this;
        }

        /**
         * Agrega un detalle propio de la accion.
         * @param key clave en camelCase, distinta de los campos fijos y no repetida
         * @param value valor, o null
         * @return este builder
         */
        public Builder detail(String key, Object value) {
            if (key == null || !DETAIL_KEY_FORMAT.matcher(key).matches()) {
                throw new IllegalArgumentException("detail key must be camel case: " + key);
            }
            if (FIXED_KEYS.contains(key) || details.containsKey(key)) {
                throw new IllegalArgumentException("detail key is already used: " + key);
            }
            details.put(key, value);
            return this;
        }

        /**
         * Cierra el evento.
         * @return el evento, inmutable
         */
        public AuditEvent build() {
            return new AuditEvent(this);
        }
    }
}
