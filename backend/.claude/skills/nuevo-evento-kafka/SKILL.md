---
name: nuevo-evento-kafka
description: Publica un evento o comando de Accounting hacia Kafka con el patrón outbox. La fila se escribe en outbox_events en la misma transacción del negocio, y un relay la publica y escribe published_at recién cuando el broker confirma la publicación. Publica en accounting.events (contratos-kafka v5), con eventType como enum y el producer de accounting.messaging.producer. No usar si el mensaje sale de un asiento de monedas o vidas, porque recordEntry ya escribe el outbox (para eso está nuevo-asiento-ledger). No usar para escuchar mensajes (para eso está nuevo-consumer-idempotente).
---

# nuevo-evento-kafka

## Jerarquía de reglas

- Manda el `CLAUDE.md` del proyecto (sección "Mensajería (Kafka, outbox, idempotencia)"). Si algo de este skill choca con él, gana el `CLAUDE.md`.
- El modelo de Accounting solo completa lo que el `CLAUDE.md` no define: nombres de eventos, payloads y columnas. Se busca con grep y no se lee entero. El `CLAUDE.md` lo ubica en `tpi-accounting/docs/accounting-modelo.md`; confirmar dónde está realmente, porque figura en sus pendientes.
- Si el modelo contradice al `CLAUDE.md`, se sigue el `CLAUDE.md` y se le avisa la diferencia al usuario.
- Si el tema está en "Pendientes" del `CLAUDE.md`, o la regla no está clara, preguntar.

## Antes de escribir código

1. Correr `no-pisar-trabajo`.
2. Explorar y proponer un plan. No escribir código hasta que el plan esté aprobado.
3. El `pom.xml` todavía no tiene `spring-kafka`. Si hay que agregarla, confirmar la versión con el usuario y no inventarla. **[TODO: Verificar vigencia con el repo real]**

## Cuándo usar este skill

- Para eventos o comandos que **no** nacen de un asiento. Ejemplo del modelo: `HOLD_EXPIRED`. El scheduler escribe la fila en `outbox_events` en la misma transacción en la que marca el hold como `RELEASED`, y el relay la publica como a cualquier otra.
- Si el mensaje sale de un asiento de monedas o vidas, no se usa: `recordEntry` ya escribe el outbox en la misma transacción (`nuevo-asiento-ledger`).
- Nunca llamar directo a otro microservicio: si solo aviso que algo pasó, es un evento.

## Tópico (`CLAUDE.md`, `contratos-kafka` v8)

- Todo lo que publica Accounting va a **`accounting.events`**: hechos, respuestas a comandos y rechazos. El consumidor los distingue por `eventType`.
- No se crean tópicos: los crea solo Tema 11. `AggregateTopicResolver` solo valida el `aggregate_type`; si hace falta uno nuevo, se agrega ahí.

## Estructura del mensaje

- `eventType` viaja como `String` en el JSON pero se mapea a un `enum` (`CLAUDE.md`). Ejemplo con los eventos de holds que publica Accounting (el nombre del enum es ilustrativo):
  ```java
  public enum HoldEventType { HOLD_CREATED, HOLD_REJECTED, HOLD_INCREASED, HOLD_CONFIRMED, HOLD_RELEASED, HOLD_EXPIRED }
  ```
  Los valores salen del modelo (grep por el dominio). No inventar valores nuevos sin preguntar.
- El `producer` es `tema-08-accounting-service`: lo pone el relay desde `accounting.messaging.producer`. No se escribe en el código de negocio.
- La key del mensaje es la `partition_key` de la fila del outbox, con el formato `studentId:courseId` (`CLAUDE.md`).
- Sobre de `contratos-kafka` v8, en snake_case y en orden: `event_id` (UUID), `event_type`, `event_version` (entero 1), `timestamp` (texto ISO-8601 UTC), `producer` y `payload`. El `event_id` es el de la fila, y el `timestamp` sale de su fecha de creación. Lo arma el relay: el caso de uso solo escribe la fila.
- El payload viaja en snake_case: el alumno y el curso van como `student_id` y `course_id`. El record se escribe en camelCase (`studentId`) y **sin** `@JsonProperty`: el nombre de cable lo pone el `ObjectMapper` común (`MappersConfig`, `SNAKE_CASE`). Solo se anota un campo cuyo nombre de cable no sale del nombre Java (`courseCohortId` → `@JsonProperty("course_id")`). Nunca un alias ni una clave en camelCase: `KafkaSnakeCaseWireTest` lo controla.
- Contratos entre servicios en JSON/OpenAPI. No acoplarse a nombres de clases de otro servicio.

## Patrón outbox (obligatorio, `CLAUDE.md`)

1. **Misma transacción.** La fila se inserta en `outbox_events` en la misma transacción que el cambio de negocio, con `published_at = NULL`.
   - Columnas del modelo: `event_id`, `aggregate_type` (resuelve el tópico destino), `aggregate_id`, `partition_key`, `event_type` y `payload`, más los campos de auditoría.
   - PK: `id BIGINT AUTO_INCREMENT`. Es la única tabla con PK numérica, porque necesita orden estricto de publicación.
2. **Relay.** Un proceso aparte lee las filas sin publicar y las manda al bus usando `partition_key` como key.
   - Según el modelo, es un `@Scheduled` cada pocos segundos que lee `WHERE published_at IS NULL ORDER BY id`.
3. **`published_at` recién cuando el broker confirma la publicación, nunca antes.**
   - No se marca al mandar el mensaje, ni en el mismo paso que el envío: se espera la confirmación exitosa del broker.
   - Si el relay se cae entre la confirmación y el `UPDATE` de `published_at`, la fila se vuelve a publicar con el mismo `eventId`, y los consumers la descartan por idempotencia.
4. **Si falla, la fila queda pendiente** y se reintenta en el ciclo siguiente.
5. **Limpieza.** Un job diario borra físicamente las filas ya publicadas hace más de N días. Nunca borra filas con `published_at = NULL`.
   - Es la única tabla del servicio con borrado físico. Todas las demás usan baja lógica.

Prohibido publicar a Kafka desde el caso de uso (`kafkaTemplate.send` dentro de la transacción de negocio).

## Auditoría de `outbox_events`

- Lleva todos los campos de auditoría: `created_datetime`, `created_user`, `last_updated_datetime`, `last_updated_user` e `is_active`. Esto lo resolvió el usuario el 2026-09-21; el `CLAUDE.md` confirma para el outbox solo el borrado físico.
- `created_user` y `last_updated_user` son `CHAR(36)`. Qué valor fijo se guarda cuando actúa el sistema (el relay, el job de limpieza, un scheduler) está **pendiente** en el `CLAUDE.md`: preguntar.

## eventType fuera del enum

- Del lado de quien consume `accounting.events`: un `eventType` que no atiende se ignora (`CLAUDE.md`). Por eso un tipo nuevo no rompe a nadie, pero tiene que quedar declarado en el AsyncAPI para que los demás equipos sepan que existe.
- El listener que hace el ruteo se escribe con `nuevo-consumer-idempotente`. El DLT es `accounting.events.DLT`.

## Logs

Cada línea de log incluye `traceId`, `spanId` y `requestId`.

## Pendientes: preguntar

- El valor de `created_user` y `last_updated_user` cuando actúa el sistema (pendiente del `CLAUDE.md`).
- El nombre del `<dominio>`, si no está en el modelo.
- El valor de N días del job de limpieza, si no está definido.

## Tests obligatorios

- **Misma transacción:** el cambio de negocio y la fila del outbox se guardan juntos; si falla uno, no queda ninguno (rollback).
- **Confirmación del broker:** `published_at` se escribe solo cuando el broker confirma. Si el envío falla o no se confirma, la fila sigue con `published_at = NULL` y se reintenta.
- **Reenvío:** una fila reintentada sale con el mismo `eventId`.
- **Key:** el mensaje sale con la `partition_key` (`studentId:courseId`) como key.
- **Limpieza:** el job borra solo las filas publicadas hace más de N días, y nunca una pendiente.

Correr los tests con `./mvnw verify`, con el wrapper y parado en `tpi-accounting/` (sección "Comandos" del `CLAUDE.md`). La tarea termina con los tests pasando.

## Al terminar

Explicar en lenguaje simple el tópico, el `eventType`, quién lo consume y qué pasa si falla la publicación.
