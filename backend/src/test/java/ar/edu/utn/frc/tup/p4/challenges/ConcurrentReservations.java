package ar.edu.utn.frc.tup.p4.challenges;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * Lanza varias reservas a la vez y devuelve que respondio cada una. Es de
 * los tests de concurrencia y del benchmark de la reserva: los hilos arrancan
 * juntos con un latch, nunca con una espera fija.
 */
final class ConcurrentReservations {

    private static final long WAIT_SECONDS = 120;

    private ConcurrentReservations() {
    }

    /** Un pedido de reserva, tal como lo hace Motor por el endpoint. */
    @FunctionalInterface
    interface Call {
        MockHttpServletResponse perform() throws Exception;
    }

    /**
     * Lo que respondio un pedido.
     * @param status codigo HTTP, o 0 si el pedido lanzo una excepcion
     * @param reason {@code reason} del 409, {@code error} del 503, o la clase de la excepcion
     */
    record Outcome(int status, String reason) {
    }

    /**
     * El resultado de una tanda.
     * @param outcomes respuesta de cada pedido
     * @param millis tiempo desde la largada hasta que respondio el ultimo
     */
    record Run(List<Outcome> outcomes, long millis) {

        long count(int status) {
            return outcomes.stream().filter(o -> o.status() == status).count();
        }

        long other() {
            return outcomes.stream().filter(o -> o.status() != 201 && o.status() != 409
                    && o.status() != 503).count();
        }
    }

    /**
     * Dispara todos los pedidos a la vez y espera a que terminen.
     * @param calls un pedido por hilo
     * @param mapper para leer el motivo del cuerpo de la respuesta
     * @return que respondio cada uno y cuanto tardo la tanda
     * @throws Exception si un hilo no termina a tiempo
     */
    static Run fire(List<Call> calls, ObjectMapper mapper) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.size());
        CountDownLatch ready = new CountDownLatch(calls.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Outcome>> futures = new ArrayList<>();
            for (Call call : calls) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return outcomeOf(call, mapper);
                }));
            }
            ready.await(WAIT_SECONDS, TimeUnit.SECONDS);
            long begin = System.nanoTime();
            start.countDown();
            List<Outcome> outcomes = new ArrayList<>();
            for (Future<Outcome> future : futures) {
                outcomes.add(future.get(WAIT_SECONDS, TimeUnit.SECONDS));
            }
            return new Run(outcomes, (System.nanoTime() - begin) / 1_000_000);
        } finally {
            pool.shutdownNow();
        }
    }

    private static Outcome outcomeOf(Call call, ObjectMapper mapper) {
        try {
            MockHttpServletResponse response = call.perform();
            return new Outcome(response.getStatus(), reasonOf(response, mapper));
        } catch (Exception e) {
            return new Outcome(0, e.getClass().getSimpleName());
        }
    }

    private static String reasonOf(MockHttpServletResponse response, ObjectMapper mapper) throws Exception {
        String body = response.getContentAsString();
        if (body.isBlank()) {
            return "";
        }
        JsonNode json = mapper.readTree(body);
        return json.path("reason").asText(json.path("error").asText(""));
    }
}
