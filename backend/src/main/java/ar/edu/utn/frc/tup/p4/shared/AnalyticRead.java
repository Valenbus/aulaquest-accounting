package ar.edu.utn.frc.tup.p4.shared;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

// SCALE-04 (#528): estas lecturas comparten el pool con los flujos que
// escriben, asi que corren como mucho app.analytics.max-concurrent a la vez;
// las demas esperan app.analytics.permit-wait y responden 503 con Retry-After.
// Las consultas de la economia, los movimientos y los ajustes llevan ademas el
// tope de app.analytics.query-timeout (AnalyticQueries); las de los reportes de
// conciliacion no, porque son por cuenta y las comparte el job. Una lectura de
// la cuenta propia de un alumno no es una de estas.
/**
 * Marks an endpoint that reads aggregates of a whole cohort or organization for
 * its teachers or admins.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface AnalyticRead {
}
