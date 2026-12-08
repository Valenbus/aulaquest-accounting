# Logs de Accounting (S1)

Reglas de logs para todo el equipo. El backend es **Log4j2**; el código sigue usando **SLF4J**, así que para escribir un log no cambia nada.

## Cómo sale una línea

```
2026-10-04T15:34:31.541-03:00 INFO  AUDIT [traceId=4bf92f3577b34da6a3ce929d0e0e4736 spanId=00f067aa0ba902b7 requestId=req-7f3a] : COINS_HISTORY_QUERY actorType=USER actor=7c9e6679-... role=ADMIN ...
```

- **Formato y destino:** `src/main/resources/log4j2-spring.xml`. Sale por consola (los logs de Docker en la plataforma), sin JSON hasta que la plataforma tenga un agregador de logs.
- **Correlación:** cada línea lleva `traceId`, `spanId` y `requestId`. Salen del MDC; cuando falta alguno se imprime `-`. No se concatenan a mano en el mensaje.
  - `traceId` y `spanId` los pone el tracer (ver `tracing.md`). En HTTP continúa la traza del `traceparent` que manda el Gateway, y `spanId` es un span propio de Accounting. Cada corrida de un job `@Scheduled` tiene su propia traza.
  - `requestId` lo pone `TraceCorrelationFilter` desde el `X-Request-Id` del Gateway. Si no llega, genera uno; si es enorme, lo corta a 128 caracteres. El cuerpo de un error HTTP (`ErrorApi`) lo devuelve como `request_id`: con ese valor se busca el caso acá. En el log la clave sigue siendo `requestId`. Cuatro jobs (`CoinHoldExpirationScheduler`, `CoinsReconciliationJob`, `LivesReconciliationJob`, `StaleReservationReleaseJob`) ponen el suyo por corrida (`<job>-<uuid>`); en los otros jobs sale `-`. `LifeHoldExpirationScheduler`, que hacía lo mismo, se eliminó con la #97.
  - Kafka (A1.1): los listeners y el relay llevan el `traceId` y el `spanId` del header `traceparent` cuando el mensaje (o la fila del outbox) trae traza. `requestId` sale con `-`, porque no viaja por Kafka. Ver la sección 12 de `docs/app_doc/persona-8-handoff.md`.
  - La traza de una fila del outbox o de un mensaje de Kafka se pone con `TraceContext` (`configs`), que la deja también como contexto vigente del tracer. Solo acepta un `traceparent` W3C, así que un valor basura no llega al log ni se reenvía.
- **Auditoría:** el logger `accounting.audit` tiene su propio appender y sale marcado `AUDIT`, después del nivel (`INFO  AUDIT`, `ERROR AUDIT`): una línea de auditoría con `result=CRITICAL` se encuentra también buscando ` ERROR `. No se repite en el log común. Para ver solo la auditoría: `docker logs accounting-service | grep ' AUDIT '`.
- **Saltos de línea:** el mensaje y los valores del MDC se escapan (`\n`, `\r`). Un valor que viene de afuera (un header, un campo de un evento, un motivo en texto libre) no puede falsear una línea de log por esos dos caminos. **El mensaje de una excepción y su stack trace no se escapan:** ocupan varias líneas, y un salto de línea dentro del mensaje de la excepción sale tal cual. Es una decisión de legibilidad; queda anotado para revisarlo en S3. Tampoco se escapan los separadores de línea Unicode U+2028 y U+0085: no se encontró un camino por HTTP que los traiga.

## Niveles

Se configuran en `application.properties` (`logging.level.*`), no en el XML, para poder cambiarlos sin tocar el formato:

- **En local:** por perfil o por variable de entorno (por ejemplo `LOGGING_LEVEL_AR_EDU_UTN_FRC_TUP_P4=DEBUG`).
- **En la plataforma:** una variable puesta en el `.env` no llega al contenedor, porque el `environment:` del compose de la plataforma es una lista fija.
  - **Sin Vault:** agregá `LOGGING_LEVEL_AR_EDU_UTN_FRC_TUP_P4: DEBUG` al `environment:` de tu copia local de `.tpi/platform/docker-compose.yml` (no se commitea) y volvé a levantar el servicio.
  - **Con Vault:** va la propiedad `logging.level.ar.edu.utn.frc.tup.p4=DEBUG` en el `app.env` que se importa por `SPRING_CONFIG_IMPORT`. Este camino todavía no se probó.

| Logger | Nivel | Por qué |
|---|---|---|
| root (librerías) | `WARN` | Spring, Hibernate y Kafka solo avisan cuando algo anda mal |
| `ar.edu.utn.frc.tup.p4` (nuestro código) | `INFO` | los hechos de negocio se ven en todos los perfiles |
| `accounting.audit` | `INFO` | la auditoría siempre sale |
| `org.hibernate.SQL` (solo `dev`) | `DEBUG` | el SQL sale por el logger, con nivel y traza. Reemplaza a `spring.jpa.show-sql`, que escribía directo en stdout. Los valores de los parámetros no se loguean |

Qué nivel usar en el código:

- **`INFO`:** un hecho de negocio (cuenta abierta, PAR-12 aplicado, corrida de un job).
- **`WARN`:** un rechazo esperable o un descuadre. Nadie tiene que hacer nada en el momento.
- **`ERROR`:** solo lo que necesita que alguien intervenga. Un error no previsto (500) siempre deja una línea `ERROR` con su stack trace (`GlobalExceptionHandler`).
- **Un invariante roto** (un saldo reservado que no cubre sus holds, un ítem con usos imposibles, un tópico que falta en el broker) es un `ERROR` cuyo mensaje **empieza** con `CRITICAL:` (`log.error("CRITICAL: ...")`). El prefijo es parte del contrato: `CriticalLogMetrics` cuenta esos eventos en `accounting.logs.critical`, por el dominio del paquete del logger, y el dashboard los muestra en la fila Auditoría. Sin el prefijo, o en otro nivel, no cuentan. Las líneas de auditoría con `result=CRITICAL` no llevan el prefijo: las cuenta `accounting.audit.lines`.
- **`DEBUG`:** detalle para diagnosticar, por ejemplo un duplicado esperable que se descarta.

## Qué no se loguea nunca

- Tokens, cookies ni credenciales.
- Headers completos ni payloads completos.
- Datos personales (nombre, mail).

Sí se loguean los identificadores técnicos (`studentId`, `accountId`, `eventId`, `holdId`) y los montos: sin ellos no se puede diagnosticar nada.

## Qué no se usa

- `System.out`, `System.err` ni `printStackTrace`.
- La API de Log4j2 directa (`org.apache.logging.log4j.*`) en `src/main`: siempre SLF4J (`@Slf4j` o `LoggerFactory.getLogger(...)`).
- Hilos propios dentro de un handler: se pierde el MDC.

## Cómo verificar un log en un test

Con `LogCapture` (`src/test/.../support/LogCapture.java`). Un test común no importa clases de Log4j2 (ni de Logback, que ya no está en el classpath). Las únicas excepciones son el propio `LogCapture` y `LoggingBackendTest`, que prueba la configuración del backend.

```java
try (LogCapture captured = LogCapture.start(MyService.class, Level.WARN)) {   // org.slf4j.event.Level
    service.doSomething();

    assertEquals(1, captured.lines(Level.WARN).size());
    assertTrue(captured.messages().get(0).contains("expected text"));
}
```

Para la auditoría está `AuditLogCapture`, que captura `accounting.audit`, filtra por acción y separa los campos de una línea (`fields`). El formato de la línea y el helper que la escribe (`AuditLogger`) están en `audit.md`.

## Versión y seguridad

- La versión de Log4j2 la maneja Spring Boot (2.25.2 con Boot 4.0.0, posterior a 2.17.1). No se fija a mano en el `pom.xml`.
- Log4j 1.x y Logback no pueden volver al classpath: `LoggingBackendTest` falla si aparecen.
