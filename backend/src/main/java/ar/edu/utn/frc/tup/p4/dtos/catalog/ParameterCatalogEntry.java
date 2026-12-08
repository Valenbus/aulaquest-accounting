package ar.edu.utn.frc.tup.p4.dtos.catalog;

/**
 * One parameter of the PARAMETER_CATALOG_DECLARED snapshot.
 * @param paramKey key in the form t08.area.name, at most 50 characters
 * @param name readable name in Spanish, at most 100 characters
 * @param description what the parameter controls, in Spanish
 * @param parameterType COURSE or SYSTEM
 * @param scope ORGANIZATION: each organization sets its own value (PLATFORM is never used)
 * @param valueType INTEGER, DECIMAL, BOOLEAN, STRING, OBJECT or ARRAY
 * @param defaultValue factory value, the one the service uses when it receives nothing
 * @param validationRules declarative rules checked by Backoffice
 * @param readiness READY when the service reads the key today, PLANNED otherwise
 */
@SuppressWarnings("PMD.CommentSize") // Checkstyle requires one @param per component
public record ParameterCatalogEntry(String paramKey, String name, String description, String parameterType,
                                    String scope, String valueType, Object defaultValue, IntegerRules validationRules,
                                    String readiness) {

    /**
     * Rules of an INTEGER parameter.
     * @param min lowest accepted value
     * @param max highest accepted value
     */
    public record IntegerRules(long min, long max) {
    }
}
