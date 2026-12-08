# Persona 8 — Entrega D1: transporte Kafka, reintentos y Dead Letter Topic

Estado al 23/09/2026: **el relay publica de verdad**, verificado contra un broker Kafka real.

Cierra el ciclo que las entregas A y C dejaron armado pero quieto. Lo que **no** entra acá
es la D2: despacho común por tópico compartido, patrón de rechazo de negocio y reenvío de
respuestas. Esos tres se construyen cuando exista al menos un listener de negocio real que
los valide.

---

## 1. Qué se agregó

| Pieza | Qué hace |
|---|---|
| `spring-boot-starter-kafka` | Trae `spring-kafka` **y** su autoconfiguración |
| `KafkaEventPublisher` | Implementa el puerto `EventPublisher`. Bloquea hasta que el broker confirma |
| `KafkaMessagingConfig` | Formato de cable del productor y política de errores de los consumidores |
| `EventPublicationException` | El broker no confirmó; el relay deja la fila pendiente. Dice si el fallo es del transporte o de la fila (ver 3b) |
| Broker en `.compose/docker-compose.yml` | Kafka 4.1 en modo KRaft, un nodo, para desarrollo |

## 2. El formato de cable vive en código, no en properties

`KafkaMessagingConfig` define serializadores, headers, `acks` y la configuración común de los
consumidores: grupo `accounting-service` (si el listener no declara otro), `auto-offset-reset=earliest`
y confirmación de offsets `ack-mode=RECORD` sin auto-commit. `application.properties` solo lleva
entorno: la dirección del broker. El grupo se puede cambiar con `accounting.messaging.consumer-group-id`.

**No es una preferencia de estilo.** `src/test/resources/application.properties` **tapa** al
de `src/main/resources` en el classpath de test. Mientras la serialización vivió en
properties, los tests corrían con una serialización distinta de la de producción y no había
forma de notarlo. El formato es contrato con otros microservicios: tiene que ser el mismo en
todos lados, y no puede depender de un archivo que un test sombrea.

> **Esto le pasa a todo el equipo**, no solo a mensajería: cualquier cosa que persona 1 a 7
> pongan en `application.properties` y quieran ver probada, hoy no se prueba.

### Tres decisiones del formato, y por qué

**El `payload` viaja como objeto anidado.** Es un `String` con JSON crudo en la base. Sin
`@JsonRawValue`, Jackson lo serializaría como string escapado:

```json
"payload": "{\"holdId\":\"h-9f21\"}"     ← mal: todos parsean dos veces
"payload": { "holdId": "h-9f21" }         ← bien, y es lo que dice el PDF
```

**El `timestamp` viaja como fecha ISO.** Por defecto Jackson serializa `OffsetDateTime`
como número epoch. Salía `1.790174130546101E9` en vez de `2026-09-19T20:22:00Z`. Lo
encontró el test, no una revisión: si se publicaba así, **todos los consumidores lo
parseaban mal**.

**El sobre se lee igual que se escribe.** `@JsonRawValue` solo actúa al serializar; al
leer, `RawJsonDeserializer` toma el objeto anidado y lo devuelve como texto JSON. Sin eso,
el primer listener que deserialice un `EventEnvelope` fallaría con cualquier mensaje.

**El mapper del sobre es una copia del común.** Sale de `MappersConfig.objectMapper()` con
`.copy()`, así lo que se le agregue al del servicio llega también a los mensajes, sin cambiar
el que usa REST.

**No viajan headers de tipo Java.** Spring Kafka agrega por defecto un header `__TypeId__`
con el nombre de nuestra clase. Eso acoplaría a Mercado, Motor y BackOffice a cómo llamamos
a una clase nuestra, que es justo lo que la normativa prohíbe. Está desactivado y hay un
test que lo verifica.

## 3. Reintentos y Dead Letter Topic

Un `DefaultErrorHandler` que **todos los listeners del servicio heredan sin configurar
nada**. Cuando escribas tu `@KafkaListener`, ya lo tenés.

| Propiedad | Default | Qué controla |
|---|---|---|
| `accounting.messaging.retry-max-attempts` | `3` | Intentos totales, contando el primero |
| `accounting.messaging.retry-backoff-millis` | `1000` | Espera fija entre reintentos |
| `accounting.messaging.dead-letter-suffix` | `.DLT` | Sufijo del Dead Letter Topic |
| `accounting.messaging.publish-timeout-seconds` | `10` | Espera de la confirmación del broker |
| `accounting.messaging.topic-check-fixed-delay` | `60000` | Milisegundos entre chequeos de tópicos, mientras falte alguno |
| `accounting.messaging.challenges-concurrency` | `3` | Hilos del listener de `challenges.events` (`ChallengeEventsListener`), aparte del común desde #440 para que la espera a Cursos por PAR-12 no frene a los comandos de Mercado. Cada hilo ocupa una conexión del pool mientras procesa |
| `accounting.messaging.market-concurrency` | `3` | Hilos del listener de `market.events`, aparte del de `accounting.events` desde MSG-02 (#522): la compra de vidas espera a Cursos por PAR-12 y frenaba a los comandos de hold que caían en su hilo. Tres, uno por partición desde #589: una compra de vidas trabada frena solo su partición. Cada hilo ocupa una conexión mientras procesa (la suma del pool está en `application.properties`) |
| `accounting.messaging.inbound-concurrency` | `3` | Hilos del listener de `accounting.events` (hasta MSG-02 atendía también `market.events`). Cada partición la atiende un solo hilo, pero no todos los productores usan la clave `studentId:courseId` (Motor y parte de Mercado usan solo `studentId`): los mensajes de una misma cuenta pueden correr en paralelo, y la consistencia la dan el lock de la cuenta y la idempotencia por `event_id`. Más hilos que particiones quedan ociosos |
| `accounting.messaging.max-poll-records` | `10` | Mensajes por lectura de cada listener que no fija el suyo. El lote entero tiene que procesarse antes de `max.poll.interval.ms` (300 s): el listener común llama a Cursos por PAR-12 (compra de vidas, cierres de Motor) y, con Cursos lento, un mensaje puede tardar hasta 14 s (token y consulta, 2 s de conexión y 5 s de lectura cada una), así que 10 son 140 s como mucho |
| `accounting.messaging.courses-max-poll-records` | `10` | Mensajes por lectura de `courses.events`: cada alta espera a Cursos por PAR-12 (el mismo cálculo); se ajusta aparte del resto |

Un valor fuera de rango (`retry-max-attempts`, `relay-batch-size`,
`publish-timeout-seconds`, `inbound-concurrency`, `max-poll-records` o
`courses-max-poll-records` menor a 1) **frena el arranque**. Antes, un `0` en los intentos
mandaba todo al DLT sin reintentar, sin ningún aviso.

Con varios hilos, dos mensajes de cuentas distintas corren a la vez. Un handler que
bloquea con una lectura con lock una clave que todavía no existe y después la inserta
(`ITEM_CONFIRMED`, `COIN_LEDGER_REVERSAL_REQUESTED`) corre en READ COMMITTED: en
REPEATABLE READ esa lectura toma un lock de hueco, y dos cuentas distintas en el mismo
hueco caen en deadlock.

**Convención de nombre: `<tópico>.DLT`.** Agotados los intentos, el mensaje va ahí con su
contenido original, en vez de bloquear la partición para siempre. Verificado de punta a
punta con un broker real.

**El DLT guarda los bytes tal cual llegaron.** El DLT publica con su propio productor
(`deadLetterProducerFactory`), no con el del relay: el `JsonSerializer` del relay convertiría
el `String` que recibe el listener en un string JSON, con comillas y escapes, y el mensaje no
se podría reprocesar sin "desenvolverlo" primero. Ese productor elige el serializador según
el tipo: `String` y `byte[]` salen sin tocar, y solo un valor que ya llegó como objeto (del
que no quedan bytes originales) sale en JSON. La key también se conserva.

**Los tópicos `.DLT` tienen que existir.** En un broker sin auto-creación, como el bus de
T11, si falta el DLT el envío falla y el mensaje vuelve a reintentarse en vez de apartarse.
Desde el sprint 2 (A0.5) el broker del compose tampoco crea tópicos solo: los crea
`accounting-kafka-init` con `.compose/init-topics.sh`, incluidos los `.DLT`.

### 3a. Conexión al broker y tópicos que tienen que existir

`spring.kafka.bootstrap-servers=${KAFKA_SERVERS:${KAFKA_BOOTSTRAP_SERVERS:localhost:9094}}`.
Toma primero `KAFKA_SERVERS`, que es la que inyecta `tpi-system-compose` (y nuestra plantilla
de `.tpi/platform`). Después `KAFKA_BOOTSTRAP_SERVERS`, la que documenta el bus de T11. Por
defecto usa `localhost:9094`, el puerto local del bus de T11 (el `9092` es el acceso por
Tailscale). El Kafka de `.compose` escucha en el mismo puerto, así que se levanta uno u otro.

**El bus de T11 no crea tópicos solo, y hoy no tiene ningún `accounting.*`** (sección 3 del
handoff). Con un tópico inexistente, el productor espera la metadata hasta agotar
`publish-timeout-seconds` y Kafka lo informa como fallo reintentable: el relay lo trata como
transporte caído y corta cada corrida en la primera fila. **Todo el outbox queda trabado**, no
solo esa clave. Para que no pase desapercibido, `KafkaTopicCheck` consulta al broker apenas
levanta el scheduler y, mientras falte alguno, repite cada
`accounting.messaging.topic-check-fixed-delay` (60 s). Si faltan tópicos, loguea `CRITICAL`
nombrándolos. Si el broker no responde, loguea `WARN` y reintenta. Nunca frena el arranque ni
el relay.

### 3b. Cómo reacciona el relay a cada fallo

| Fallo | Ejemplo | Qué hace el relay |
|---|---|---|
| Del transporte | Broker caído, timeout, líder en elección (`RetriableException` de Kafka) | Corta el lote: seguir solo sumaría esperas |
| De la fila | Mensaje demasiado grande, no serializable, sin tópico | Frena **solo su clave**, con log `CRITICAL`; las demás claves siguen saliendo |
| Al marcar `published_at` | La base no responde después de publicar | Corta el lote. La fila se reenvía en la próxima corrida con el mismo `eventId` y el consumidor la descarta como duplicado |
| No hay transporte | Ningún `EventPublisher` en el contexto | No publica y avisa **una vez** con log `CRITICAL` |

En todos los casos la fila queda pendiente y **nada posterior de la misma clave sale antes
que ella**. Las filas de una clave frenada **no ocupan el lote**: la corrida sigue avanzando
por `id`, excluyendo esas claves en la consulta, hasta publicar el lote completo o quedarse
sin filas. Así una clave trabada no deja sin publicar a todas las demás.

**Una sola corrida a la vez entre todas las instancias.** Si el servicio corre en varias
instancias, dos relays leerían las mismas filas y podrían publicar una fila posterior de una
clave antes que la anterior. Cada corrida toma primero un lock con nombre de MySQL
(`GET_LOCK('accounting-outbox-relay', 0)`), sobre una conexión que mantiene hasta terminar. Si
otra instancia lo tiene, esa corrida no hace nada. Si la instancia muere, MySQL suelta el lock
al cerrarse la sesión.

### Lo que sigue siendo tuyo, no del error handler

Un **rechazo de negocio** (`HOLD_REJECTED`, `LIQUIDATION_REJECTED`) **no es un error
técnico**: es un resultado válido y terminal. Se registra como procesado, se publica el
rechazo y se confirma el consumo. **No debe llegar nunca al error handler ni al DLT.**

El error handler es solo para fallos técnicos transitorios: la base no respondió, un
timeout. Cómo publicar un rechazo que nace de una excepción es el patrón de la D2.

## 4. Tests

6 tests nuevos contra un broker Kafka real con Testcontainers.

| Test | Qué demuestra |
|---|---|
| `relayPublishesToTheRealBroker` | El relay publica al tópico resuelto por `aggregate_type`, con `partition_key` como key |
| `payloadTravelsAsANestedObject` | El payload sale como objeto, no como string escapado |
| `wireEnvelopeMatchesTheAgreedContract` | Los cinco campos, el `producer` constante y el timestamp ISO |
| `doesNotLeakJavaTypeHeaders` | No viaja `__TypeId__` |
| `exhaustedRetriesEndInTheDeadLetterTopic` | Tres intentos y después al DLT. Un JSON publicado por otro servicio con `StringSerializer` llega al DLT idéntico, con su key |
| `deadLetterTopicFollowsTheNamingConvention` | El nombre es `<tópico>.DLT` |
| `reportsOnlyTheTopicsMissingFromTheBroker` | `KafkaTopicCheck` devuelve solo los tópicos que no existen en el broker |
| `queryTimesOutWhenTheBrokerIsDown` / `scheduledCheckOnlyWarnsWhenTheBrokerIsDown` | Con el broker caído, el chequeo falla por timeout y solo avisa: no lanza ni se cuelga |

**El build ahora necesita Docker con dos contenedores**: MySQL y Kafka. Es el punto a
cerrar con persona 7, dueña del entorno común de pruebas.

## 5. Para el resto del equipo

Cuando escribas tu listener, esto ya está resuelto y no tenés que configurar nada:

- El **grupo de consumidores** es `accounting-service`, uno solo para todo el servicio. No
  declares `groupId` en tu `@KafkaListener`: lo toma de la configuración común, también en tests.
- La **confirmación del offset** es `ack-mode=RECORD` sin auto-commit: se confirma al
  terminar cada mensaje, o sea **después** del commit de tu transacción. Nunca antes. Vive
  en `KafkaMessagingConfig`, así que también rige en los tests.
- El **scheduler** está apagado en los tests (`accounting.messaging.scheduling-enabled=false`
  en el `application.properties` de test): si tu test necesita el relay, llamalo a mano.
- Los **reintentos y el DLT** los heredás del error handler común.
- Para **publicar**, no uses `kafkaTemplate` directamente: escribí en el outbox con
  `OutboxEventPort.append(...)` dentro de tu transacción y el relay se ocupa. Publicar desde
  un caso de uso rompe la atomicidad entre el cambio de negocio y su evento.

## 6. Pendientes

| Pendiente | Responsable |
|---|---|
| Despacho común para `market.events` (personas 3 y 5) y `challenges.events` (personas 6 y 7) | Persona 8, D2 |
| Crear en el bus de T11 los `accounting.*.events`: el bus no crea tópicos solo y hoy no tiene ninguno de Accounting. Detalle en la sección 3 del handoff | Persona 8 con T11 |
| Patrón de rechazo de negocio (personas 4, 6 y 7) | Persona 8, D2 |
| Reenvío de respuestas ante comando repetido | Persona 8, D2 — persona 4 dio el OK a reusar el `eventId` original (comentario en #11). Falta definir: volver a pendiente la fila original o crear una nueva si la limpieza ya la borró; en ese caso `result_payload` guarda `eventId`, tipo y contenido |
| Campos NOT NULL sin dato en rechazos de holds: `aggregate_id` cuando el hold no llegó a existir (propuesta de persona 4: el `orderId`) y `partition_key` cuando el `holdId` no existe (propuesta: la key del mensaje entrante, o el `holdId`) | Persona 8, D2, con persona 4 |
| El despacho de D2 no puede forzar "idempotencia primero" en todos los listeners: la cancelación de subasta por `orderId` registra el comando al final, liberando cada hold en su propia transacción | Persona 8, D2 |
| Registrar en la convención: motivo `ACCOUNT_INACTIVE` en `HOLD_REJECTED`, y `HOLD_RELEASE_REQUESTED` con `orderId` (libera todos los holds de la orden) o con `holdId`, nunca los dos | Persona 4 |
| DLT para mensajes mal formados (fallo de deserialización) | D2: la deserialización del sobre entrante vive con el despacho común |
| Errores no reintentables: un `eventType` desconocido o un sobre mal formado van directo al DLT, sin los 3 reintentos (`addNotRetryableExceptions` en el error handler) | Persona 8, D2 |
| Procedimiento para destrabar a mano una clave que el relay frenó porque el broker rechaza una fila para siempre (hoy loguea `CRITICAL` en cada corrida). Hay que definir qué se hace con esa fila, porque el outbox solo admite el borrado físico del job de limpieza | Persona 8 con el equipo |
| Dos contenedores para correr el build | Persona 7 |
| Broker de Kafka en el entorno común de pruebas | Persona 7 |
| El `application.properties` de test tapa al de main (mensajería ya no depende de él) | Equipo |
| `aggregate_id` es `CHAR(36) NOT NULL` (V7): si en un `HOLD_REJECTED` se usa el `orderId` de Mercado y no es un UUID de 36 caracteres, el INSERT del outbox falla y se deshace la transacción de negocio. Confirmar el formato del `orderId` o elegir otro valor | Persona 8 con persona 4, antes de la D2 |
