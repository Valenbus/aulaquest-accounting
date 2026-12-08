# Trazas de Accounting (S2)

Accounting traza con **Micrometer Tracing** sobre **OpenTelemetry** (`spring-boot-starter-opentelemetry`, con las versiones que maneja Spring Boot). La traza es lo que une las líneas de log de un mismo caso: `traceId` y `spanId` salen en cada línea (ver `logs.md`).

## Qué hace hoy

| Entrada | Qué pasa | Quién lo hace |
|---|---|---|
| HTTP desde el Gateway | Se **continúa** la traza del `traceparent` (W3C): mismo `traceId`, y un `spanId` propio de Accounting, hijo del span del Gateway. Sin `traceparent` se empieza una traza | Spring (observación del servidor HTTP) |
| Jobs `@Scheduled` | Cada corrida tiene su propio span y su propia traza. Son 13: `OutboxRelay`, `OutboxCleanupJob`, `OutboxBacklogMetricsJob`, `KafkaTopicCheck`, `CoinHoldExpirationScheduler`, `InventoryExpirationScheduler`, `CoinsReconciliationJob`, `LivesReconciliationJob`, `StaleReservationReleaseJob`, `AuditRetentionJob`, `AuditTableSizeMetricsJob`, `AccountArchiveRecoveryDispatcher` y `HoldParametersBootstrap`. No hay código en el job, salvo los dos últimos, que además abren su traza con nombre (fila siguiente) | Spring (observación de tareas programadas) |
| Relay después de un commit | Cada corrida que despierta un commit tiene su propio span y su propia traza (`outbox-relay-on-commit`), igual que una corrida programada. Cada fila se publica igual que siempre, con la traza que guardó al escribirse | `OutboxRelayTrigger`, con `TracePropagation.newTrace` |
| Arranque y refrescos | Cada corrida, al arrancar y después periódicamente, va en una traza propia: la recuperación de archivados pendientes (`account-archive-recovery`) y la lectura de los parámetros de holds de Backoffice (`hold-parameters-refresh`), cuyo GET al Gateway sale con `traceparent`. La carga inicial de PAR-12 de Backoffice (`par12-startup-load`) se borró el 2026-10-30 | `AccountArchiveRecoveryDispatcher` y `HoldParametersBootstrap`, con `TracePropagation.newTrace` |
| Archivado aceptado | Después del commit, el trabajo salta al executor `account-archive-` y continúa el `traceparent` y la organización del evento en el span `account-archive`, aunque ya no corre en el hilo consumidor de Kafka | `AccountArchiveRecoveryDispatcher`, con `TracePropagation.continueTrace` |
| Llamadas al Gateway | Llevan el `traceparent` del trabajo actual (misma traza, span de Accounting) y el `X-Request-Id` | `TraceHeadersInterceptor` |
| Kafka (outbox, relay, consumo) | La fila del outbox guarda el `traceparent` del trabajo que la escribió (el span de Accounting en HTTP, el del job en un job). El relay la publica con esa traza como header, y el consumo sigue la traza del header que llega. Una fila o un mensaje sin traza se procesa sin traza | `TraceContext` (A1.1, #106), conectado al tracer (ver abajo) |

`requestId` no es parte de la traza: lo pone `TraceCorrelationFilter` desde el `X-Request-Id` del Gateway. Si no llega, genera uno; si es enorme, lo corta a 128 caracteres. Cuatro jobs además ponen el suyo por corrida (`<job>-<uuid>`): `CoinHoldExpirationScheduler`, `CoinsReconciliationJob`, `LivesReconciliationJob` y `StaleReservationReleaseJob`.

## Exportación de spans: apagada

La plataforma no tiene colector OTLP. Accounting **no exporta spans** salvo que se defina `OTEL_EXPORTER_OTLP_ENDPOINT` con la URL base del colector (por ejemplo `http://collector:4318`). Vacía o ausente, no hay exportador (`TracingExportConfig`). Los logs llevan `traceId` y `spanId` igual: no dependen de exportar.

- **Sampling:** 1.0 en `dev` (se traza todo). En otros perfiles queda el default de Spring Boot (0.1). El sampling decide qué spans se exportan; los ids salen en el log aunque el span no se muestree.
- **Métricas:** siguen por Prometheus (`/actuator/prometheus`). El registro OTLP de métricas que trae el starter está excluido en el `pom.xml`.
- **No usar `management.tracing.export.enabled=false`:** además de la exportación apaga la propagación, y la traza del Gateway deja de continuarse. Los tests de Spring Boot lo ponen solos; un test que necesite la traza lleva `@AutoConfigureTracing` (ver `HttpTracingTest`).

## `TraceContext` y el tracer

El outbox, el relay y el interceptor de consumo usan `configs/TraceContext` (A1.1), una clase estática. Con el tracer adentro sigue siendo su punto de entrada, y por dentro pasa por el tracer:

- `TraceContext.open(traceparent)`: deja esa traza como **contexto vigente del tracer**, sin crear un span, y pone `traceId` y `spanId` en los logs. Lo que corra adentro (una llamada al Gateway, un span nuevo) continúa esa traza. Un valor `null` o que no es W3C no cambia nada.
- `TraceContext.openOnly(traceparent)`: igual, pero `null` o inválido significa "sin traza". Lo usa el relay: una fila sin traza se publica sin traza, no con la de la corrida del job.
- `TraceContext.current()`: la traza del trabajo en curso. Adentro de un `open` es el `traceparent` tal como llegó; afuera es el span en el que está el tracer (un pedido HTTP, un job, un `newTrace`). Por eso una fila del outbox escrita en un pedido HTTP guarda el span de Accounting, no el del Gateway.
- La conexión la hace `TracePropagation` al crearse (`TraceContext.connect`). Sin tracer conectado (un test unitario), `TraceContext` trabaja solo sobre el MDC, con el mismo resultado para quien lo llama.
- El consumo no crea un span propio: el `spanId` de sus logs es el del que mandó el mensaje. Para un span propio está `TracePropagation.open` (abajo); todavía no lo usa nadie.

## `TracePropagation`: llevar la traza por un salto que el tracer no ve

`services/tracing/TracePropagation` es la API del tracer para el código que necesita un span propio. Lo único que viaja es el `traceparent` (texto W3C).

```java
// Al escribir el outbox, en la transacción del negocio: guardar la traza del pedido.
Optional<String> traceparent = tracePropagation.currentTraceparent();

// En el relay, al publicar la fila: mandarlo como header "traceparent" del mensaje.

// Al consumir: seguir esa traza mientras se procesa el mensaje.
tracePropagation.continueTrace(traceparentDelHeader, "accounting.events process", () -> handler.handle(envelope));
```

- `currentTraceparent()`: el `traceparent` del trabajo en curso, o vacío si no hay traza.
- `continueTrace(traceparent, nombre, acción)`: corre la acción en un span hijo de ese `traceparent`. Si viene `null`, vacío o mal formado, empieza una traza nueva: nunca falla por el header. La acción puede devolver algo (`Supplier`) o no (`Runnable`).
- `open(traceparent, nombre)`: lo mismo, pero devuelve un alcance que se cierra después (`try-with-resources` o a mano, en el mismo hilo). Es para un trabajo que empieza y termina en dos llamadas distintas, como un `RecordInterceptor` de Kafka (`intercept` y `afterRecord`), donde no se puede envolver la acción en un lambda.
- `newTrace(nombre, acción)`: para trabajo que nadie pidió desde afuera.
- El nombre del span es fijo y sin ids (`studentId`, `eventId`, etc. no van en el nombre).
- El MDC se llena y se limpia solo dentro de la acción. No abras hilos propios adentro: se pierde.
- **Antes de que termine el arranque:** Spring Boot conecta el tracer con el MDC recién cuando el contexto termina de levantar. Un trabajo que corre antes (la carga inicial de PAR-12, hoy apagada, que tiene que terminar antes de que arranquen los listeners de Kafka) ya tiene span y manda `traceparent`, pero el tracer todavía no escribe en el MDC. `TracePropagation` lo cubre: si el tracer no puso `traceId` y `spanId`, los pone y los saca él. Es el único lugar que toca esas dos claves a mano.

## Cómo se prueba

- `TraceContextWithTracerTest`: con el tracer real, una traza abierta con `TraceContext` es el contexto vigente del tracer y se reenvía sin cambios; `openOnly` sin traza deja sin traza aun dentro de un span; y el alcance de `TracePropagation.open`.
- `HttpTracingTest`: la traza del Gateway continúa, sin `traceparent` se crea una, el MDC queda limpio, y sin colector no hay exportador.
- `ScheduledJobTracingTest`: cada corrida de un `@Scheduled` tiene su traza.
- `TracingExportConfigTest`: el exportador aparece solo con `OTEL_EXPORTER_OTLP_ENDPOINT`.
- `TraceCorrelationFilterTest`: `requestId` presente, generado y con tope.
