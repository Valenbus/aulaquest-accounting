# Persona 8 — Entrega C: relay y limpieza del outbox

Estado al 23/09/2026: **relay y job de limpieza implementados y probados contra MySQL real**.
Se apoya en la Entrega A (PR #10), que publica los contratos de idempotencia y outbox.

**Todavía no hay transporte.** No hay `spring-kafka`, ni broker, ni política de reintentos,
ni Dead Letter Topic, ni despacho común por tópico. Eso es la Entrega D. Hasta entonces el
relay está escrito, probado y quieto: sin un `EventPublisher` en el contexto no publica
nada y las filas se acumulan pendientes. Es el estado honesto — preferimos que el outbox
crezca a que algo finja haber publicado.

---

## 1. Qué se agregó

| Pieza | Qué hace |
|---|---|
| `EventPublisher` | Puerto del transporte. No retorna hasta que el broker confirma; si falla, lanza |
| `OutboxRelay` | `@Scheduled`: lee las filas pendientes, arma el sobre, resuelve el tópico, publica y marca `published_at` |
| `OutboxPublicationRecorder` | Marca cada fila publicada en su propia transacción |
| `OutboxCleanupJob` | `@Scheduled`: borra las filas publicadas hace más de N días |
| `MessagingProperties` | Lote, cadencia y retención, configurables |
| `MessagingSchedulingConfig` | Habilita los jobs en segundo plano |

Se ampliaron tres consultas en `JpaOutboxEventRepository`: `findPendingBatch`,
`markPublished` y `deletePublishedBefore`.

## 2. Cómo funciona el relay

1. Toma un lote de `WHERE published_at IS NULL ORDER BY id`. **El orden lo da el `id`
   autoincremental, no la fecha**: dos filas insertadas en la misma transacción pueden
   empatar al microsegundo, y ahí el orden quedaría indefinido.
2. Por cada fila: resuelve el tópico por `(aggregateType, eventType)`, arma el sobre
   (`eventId`, `eventType`, `timestamp`, `producer`, `payload`) y publica usando
   `partition_key` como key del mensaje.
3. **Recién cuando el transporte confirmó**, marca `published_at`, en una transacción
   propia y corta por fila.
4. Si una fila falla, **solo esa** queda pendiente: las demás del lote se publican igual.
   Se reintenta sola en la corrida siguiente, **con el mismo `eventId`**.

El `eventId` no se regenera nunca. Si el relay lo generara al publicar, cada reintento
sería un evento distinto y rompería la idempotencia de todos los que nos consumen.

Esto es **at-least-once, no exactly-once**: si el transporte confirma pero el proceso se
cae antes de marcar la fila, el evento sale dos veces con el mismo `eventId`. Por eso todos
los consumidores, dentro y fuera de Accounting, tienen que tolerar un duplicado. Del lado
de Accounting como consumidor, eso es exactamente lo que garantiza `processed_events`.

### Por qué `OutboxPublicationRecorder` vive aparte

Marcar tiene que ocurrir en su propia transacción, una por fila. Si el relay llamara a un
método `@Transactional` de sí mismo, la llamada no pasaría por el proxy de Spring y la
anotación quedaría sin efecto — un fallo silencioso clásico. Separarlo en otro bean lo
evita.

## 3. La limpieza

Un job diario borra las filas con `published_at` más viejo que la retención configurada
(7 días por defecto). **Nunca borra una fila pendiente**, sin importar su antigüedad: sería
perder un evento que todavía nadie publicó.

Borrar acá no viola la inmutabilidad del sistema. El registro permanente de negocio son
`coins_ledgers` y `lives_ledgers`; el outbox es un buzón de salida transitorio. Es la única
tabla del servicio con borrado físico.

**`processed_events` no se toca.** Es la memoria de qué mensajes vio Accounting: borrarla
no perdería dinero, pero dejaría al servicio sin forma de reconocer una reentrega. Hay un
test que lo fija.

> **Pendiente heredado:** los triggers de `V10` escriben en `outbox_events_audit` en cada
> INSERT y cada UPDATE, o sea dos filas de auditoría por evento. El job purga
> `outbox_events`, pero el espejo sigue creciendo. **La limpieza, tal como está, no resuelve
> el crecimiento real.** Hay que decidirlo con FColombe y el equipo.

## 4. Configuración

| Propiedad | Default | Qué controla |
|---|---|---|
| `accounting.messaging.relay-fixed-delay` | `150` (env `ACCOUNTING_MESSAGING_RELAY_FIXED_DELAY`) | Milisegundos entre corridas del relay (era `1000` hasta #440 y `250` hasta este cambio: cada respuesta a Mercado esperaba una corrida) |
| `accounting.messaging.relay-batch-size` | `100` | Filas por corrida |
| `accounting.messaging.cleanup-cron` | `0 0 3 * * *` | Cadencia de la limpieza |
| `accounting.messaging.cleanup-retention-days` | `7` | Días que se conservan las publicadas |
| `accounting.messaging.cleanup-batch-size` | `1000` | Filas que borra la limpieza por tanda, cada tanda en su propia transacción READ COMMITTED (B19) |
| `accounting.messaging.scheduling-enabled` | `true` | Apaga los jobs; los tests lo usan para dispararlos a mano |

`@EnableScheduling` queda habilitado para todo el servicio. **Personas 4 y 6 lo van a
necesitar** para sus `HoldExpirationScheduler` y `LifeHoldExpirationScheduler` (este último
se eliminó después con la #97, porque los life holds ya no vencen por tiempo): ya está
puesto, no hace falta que lo agreguen de nuevo.

## 5. Tests

11 tests nuevos, todos contra MySQL 8 real con Testcontainers.

| Escenario del plan | Qué demuestra |
|---|---|
| C.14 | Publica solo las pendientes, en orden de `id`, y una segunda corrida no repite |
| C.15 | `published_at` se escribe recién cuando el transporte confirmó |
| C.16 | Si falla el envío se corta el lote: ninguna fila posterior sale antes que la que falló, y al recuperarse salen en orden. Además `max.block.ms` queda en el timeout del relay (10 s), así con Kafka caído una corrida no bloquea al scheduler durante una hora |
| C.16b | Una fila sin tópico (ruteo que cambió entre versiones) frena solo su `partition_key`, con log CRÍTICO; las demás claves siguen saliendo |
| C.17 | La fila que falló se retoma en el ciclo siguiente **con el mismo `eventId`** |
| C.18 | El sobre lleva exactamente los cinco campos acordados — verificado por reflexión, así que si alguien agrega un campo interno al sobre, el test cae |
| C.19 / C.20 | El tópico se resuelve por agregado y la `partition_key` viaja como key |
| D.21 | Borra solo las publicadas más viejas que el umbral |
| D.22 | Nunca borra una pendiente, sin importar su antigüedad |
| D.23 | `processed_events` queda intacta |

Los tests usan `RecordingEventPublisher`, un transporte de mentira que anota lo que salió y
puede fallar a pedido. Eso permite probar toda la lógica del relay sin broker — y cuando la
Entrega D enchufe Kafka, la lógica ya está verificada y no se toca.

## 6. Qué falta para que esto publique de verdad

1. `spring-kafka` en el `pom.xml`. Spring Boot 4.0.0 ya gestiona la versión (`4.0.0`), así
   que no hay que inventar ninguna.
2. Un broker en `.compose/docker-compose.yml`.
3. `KafkaEventPublisher`, la implementación real del puerto.
4. Política de reintentos y Dead Letter Topic.
5. Despacho común para `market.events` (personas 3 y 5). Antes figuraba como `market.orders.events`, que no existe en el bus: ver la sección 3 del handoff.

Todo eso es la Entrega D.
