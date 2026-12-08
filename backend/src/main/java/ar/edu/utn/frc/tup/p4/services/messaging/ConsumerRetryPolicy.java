package ar.edu.utn.frc.tup.p4.services.messaging;

import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.ExponentialBackOff;
import org.springframework.util.backoff.FixedBackOff;

// La espera ocurre en el hilo del container y frena sus particiones: por eso
// el tope total es chico (60 s) y mas largo que eso es un topico de reintento.
/**
 * Cuanto se espera entre reintentos de un consumidor. Una falla de una
 * dependencia que vuelve sola (Cursos caido) espera cada vez mas, hasta un
 * tope; el resto, la espera fija de siempre.
 */
public final class ConsumerRetryPolicy {

    private ConsumerRetryPolicy() {
    }

    /**
     * Espera que corresponde a una falla.
     * @param properties intentos y esperas del servicio
     * @param failure falla que llego al manejador de errores, envuelta o no
     * @return exponencial con tope si la dependencia no responde; fija si no
     */
    public static BackOff backOffFor(MessagingProperties properties, Throwable failure) {
        if (!isTransientDependencyFailure(failure)) {
            return new FixedBackOff(properties.getRetryBackoffMillis(), properties.getRetryMaxAttempts() - 1);
        }
        ExponentialBackOff backOff = new ExponentialBackOff(
                properties.getDependencyRetryInitialMillis(), properties.getDependencyRetryMultiplier());
        backOff.setMaxInterval(properties.getDependencyRetryMaxIntervalMillis());
        backOff.setMaxElapsedTime(properties.getDependencyRetryMaxElapsedMillis());
        return backOff;
    }

    /**
     * Dice si la falla es de una dependencia que no respondio y puede volver.
     * Decide la primera llamada al Gateway de la cadena: solo UNAVAILABLE
     * (timeout, conexion rechazada, 429, 502, 503 o 504). Un PAR-12 que falta
     * sin otra causa tambien: Cursos no llego a contestar.
     * @param failure falla, o null
     * @return true si conviene esperar mas antes de rendirse
     */
    public static boolean isTransientDependencyFailure(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof GatewayCallException gateway) {
                return gateway.getReason() == GatewayCallException.Reason.UNAVAILABLE;
            }
            if (cause instanceof LifeParametersUnavailableException && cause.getCause() == null) {
                return true;
            }
        }
        return false;
    }
}
