# Persona 8 — Entrega A: contratos de idempotencia y outbox

Estado al 23/09/2026: **contratos publicados y verificados contra MySQL real**.
Todavía **no** es la infraestructura de mensajería completa. No hay relay, ni job de
limpieza, ni `spring-kafka`, ni política de reintentos, ni Dead Letter Topic, ni despacho
común por tópico. Son las entregas B a D del plan.

Esta entrega existe para una sola cosa: que las otras siete personas puedan escribir sus
listeners y sus escritores de ledger **hoy**, sin esperar nada más de persona 8.

---

## 1. Lo que ya podés usar

Dos interfaces. Las inyectás y listo.

```java
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
```

| Operación | Qué hace |
|---|---|
| `registerIfAbsent(eventId, eventType, sourceService)` | Registra el mensaje. Devuelve **1** si es nuevo, **0** si ya se había procesado. Nunca lanza excepción por duplicado. |
| `saveResultPayload(eventId, resultPayload)` | Guarda la respuesta de un comando ya registrado. **Este es el camino normal** para comandos. |
| `findResultPayload(eventId)` | Devuelve la respuesta ya calculada de un mensaje reentregado. Vacío si no guardó ninguna. |
| `OutboxEventPort.append(OutboxMessage)` | Encola un evento de salida dentro de tu transacción. No publica nada. |

`OutboxMessage` lleva, en este orden: `eventId`, `aggregateType`, `aggregateId`,
`partitionKey`, `eventType`, `payload`. Tiene constructor completo y `builder()`.

**Dos diferencias respecto del PDF, ambas deliberadas:**

- **`append` recibe un objeto en vez de seis `String` sueltos.** Seis parámetros
  posicionales del mismo tipo son una invitación a cruzar `aggregateId` con
  `partitionKey` sin que el compilador diga nada.
- **No existe la variante `registerIfAbsent(..., resultPayload)`.** El propio diseño
  original advierte que casi nunca sirve: la respuesta recién existe cuando terminó la
  lógica de negocio, y para entonces el registro ya tuvo que ocurrir. Dejar una sola
  forma correcta evita el error de usar la equivocada.

El usuario que queda en las columnas de auditoría lo resuelve la infraestructura, no vos.

### Secuencia estándar de cualquier listener

Es la misma para las siete personas. Cualquier desvío rompe una garantía.

```java
@KafkaListener(topics = "accounting.holds.commands")
@Transactional                                   // 1. abrir la transacción
public void onHoldCommand(HoldCommand command) {

    // 2. idempotencia PRIMERO, antes de tocar nada
    if (processedEvents.registerIfAbsent(
            command.eventId(), command.eventType(), command.producer()) == 0) {
        // ya procesado: un evento se descarta, un comando reenvía su respuesta (ver 5)
        return;
    }

    // 3. la lógica de negocio, que es tuya
    CoinHold hold = holdTransactionService.createHold(...);

    // 4. el evento de salida, en esta misma transacción
    outboxEventPort.append(OutboxMessage.builder()
            .eventId(UUID.randomUUID().toString())  // eventId del evento que publicás
            .aggregateType("COIN_HOLD")             // resuelve el tópico
            .aggregateId(hold.getId())
            .partitionKey(studentId + ":" + courseId)
            .eventType("HOLD_CREATED")
            .payload(payloadJson)                   // contenido tuyo, JSON crudo
            .build());

    // 5. si es un comando que debe respuesta, guardala para poder reenviarla
    processedEvents.saveResultPayload(command.eventId(), payloadJson);

    // 6. commit (al salir del método)
    // 7. recién DESPUÉS del commit se confirma el offset de Kafka. Nunca antes.
}
```

**Las dos interfaces exigen una transacción ya abierta** (`Propagation.MANDATORY`). Si las
llamás fuera de una, fallan con `IllegalTransactionStateException`. Es a propósito: si el
registro de idempotencia commiteara aparte del cambio de negocio, un rollback del negocio
dejaría el mensaje marcado como procesado y el efecto perdido para siempre.

### Cuándo guardar `resultPayload` y cuándo no

La regla es qué espera el que mandó el mensaje.

| Guardan respuesta (comandos) | No guardan (eventos de consecuencia) |
|---|---|
| Los cuatro comandos de `coin_holds` (persona 4) | `STUDENT_ENROLLED`, `STUDENT_UNENROLLED`, `COURSE_COHORT_ARCHIVED` (persona 1) |
| `ITEM_EQUIP_REQUESTED` (persona 5) | `ITEM_CONFIRMED` (persona 5) |
| ~~`CHALLENGE_ATTEMPT_RESERVATION_REQUESTED` (persona 6)~~ reemplazado por el endpoint `POST .../challenge-reservations` (PR #55), sin idempotencia por evento | `LIFE_PURCHASE_CONFIRMED` (persona 3) |
| `COIN_LEDGER_REVERSAL_REQUESTED` (persona 2) | `CHALLENGE_APPROVED` / `CHALLENGE_DISAPPROVED` (persona 7) |

Un rechazo de negocio **también es una respuesta**: un `HOLD_REJECTED` se guarda y se
reenvía igual que un éxito.

El orden es siempre el mismo: `registerIfAbsent` primero, después la lógica, después
`saveResultPayload`. No hay atajo, y es a propósito.

---

## 2. Convención de tópicos consolidada

> **Desactualizado (2026-09-26).** Esta tabla es la propuesta original. El bus real de T11 no
> tiene ningún `accounting.*` y los tópicos de entrada se llaman `courses.events`,
> `market.events` y `challenges.events`. El estado vigente está en la sección 3 del
> [handoff](persona-8-handoff.md).

Patrón: `accounting.<dominio>.commands` para intenciones, `accounting.<dominio>.events`
para hechos. Un par por **dominio que se comunica con otro microservicio**, no por tabla.

| Dominio | Entrante (comando) | Saliente (evento) | Dueño |
|---|---|---|---|
| Matriculación y parámetros | `course-events` (Cursos); tópico de BackOffice para `PARAMETER_UPDATED` | — | 1 |
| Ledger de monedas | `accounting.ledger.commands` (BackOffice, **a confirmar**) | `accounting.ledger.events` | 2 |
| Ledger de vidas | — | `accounting.ledger.events` | 3 |
| Holds de monedas | `accounting.holds.commands` (Mercado) | `accounting.holds.events` | 4 |
| Inventario | `market.orders.events` (Mercado); tópico de Roadmap | `accounting.ledger.events` y `accounting.items.events` | 5 |
| Reserva de vidas/ítems | ~~`challenges.reservations` (Motor)~~ reemplazado por el endpoint `POST .../challenge-reservations` (PR #55) | — | 6 |
| Liquidación de desafíos | `challenges.resolutions` (Motor) | `accounting.challenges.events` | 7 |

### La ambigüedad de `accounting.holds`, resuelta

El PDF usa `accounting.holds` como ejemplo para tres cosas distintas: las respuestas de
reserva de monedas, las de reserva de vidas/ítems y `ITEM_EQUIP_RESULT`. El propio PDF
advierte que ese nombre necesita confirmarse.

**Queda reservado para los holds de monedas y nada más.**

- Persona 4 → `accounting.holds.events`
- Persona 6 → `accounting.challenges.events`
- Persona 5, para `ITEM_EQUIP_RESULT` → `accounting.items.events`

El motivo es la regla del proyecto: un par de tópicos por dominio que se comunica, no un
tópico compartido entre dominios que no tienen relación de negocio. Equipar un ítem desde
Roadmap y pujar en una subasta de Mercado no tienen nada que ver entre sí.

`challenges.reservations` y `challenges.resolutions` son **contrato de Motor**. No los
renombramos. Si hay discrepancia con lo que Motor implemente, se confirma con ese equipo.

### `aggregate_type` no alcanza para resolver el tópico

El diseño original decía "resolvé el tópico a partir de `aggregate_type`". No funciona:
persona 5 publica `ITEM_CREDITED` a `accounting.ledger.events` y `ITEM_EQUIP_RESULT` /
`ITEM_UNEQUIP_RESULT` a `accounting.items.events`. Mismo agregado, dos destinos.
`ITEM_UNEQUIP_RESULT` no figura en el modelo (ahí el desequipado también responde con
`ITEM_EQUIP_RESULT`): lo agregó persona 5 y hay que sumarlo a la convención.

El resolutor busca primero el par `(aggregateType, eventType)` y después `aggregateType`
solo. Cada dominio declara un destino por defecto y sobrescribe únicamente los eventos que
van a otro lado. `aggregate_type` es una **clave de ruteo**, no el nombre de la entidad.

Valores registrados hoy: `COINS_LEDGER`, `LIVES_LEDGER`, `INVENTORY_ITEM`, `COIN_HOLD`,
`LIFE_HOLD`, `CHALLENGE`. **Si tu dominio necesita otro, avisame y lo agrego** — un
`aggregateType` sin ruta registrada hace fallar el `append` en tu propia transacción, que
es mejor que dejar filas que el relay nunca va a poder publicar.

### `eventType` como enum

`eventType` viaja como `String` en el JSON pero **se mapea a un enum en tu código**. Es lo
que te permite validar que el valor recibido es uno de los esperados para ese tópico y
mandar al Dead Letter Topic cualquier cosa que no coincida. El enum de cada dominio es
tuyo: `CoinHoldCommandType`, `ChallengeEventType`, etc.

---

## 3. Reenvío de respuestas: qué investigué y qué propongo

El diseño original dejaba dos agujeros y su propuesta de arreglo le pedía a **Mercado,
Motor y BackOffice** que deduplicaran por `correlationId`. Son tres equipos externos con
contratos todavía abiertos: comprometer eso es apostar a algo que no controlamos.

**Los dos problemas son reales:**

1. La respuesta se conoce *después* de registrar, así que la variante de cuatro parámetros
   no sirve para el orden real. → Resuelto con `saveResultPayload`, ya implementado.
2. Republicar choca con `outbox_events.event_id UNIQUE`, que existe de verdad en la
   migración `V7`.

**Propuesta que no le cambia el contrato a nadie de afuera:**

Guardar en `result_payload` la respuesta **junto con el `eventId` con el que se publicó**.
Ante una reentrega, buscar esa fila en el outbox por ese mismo `eventId`:

| Estado de la fila | Qué hacer |
|---|---|
| Existe, `published_at IS NULL` | Nada. El relay todavía la va a publicar. |
| Existe, `published_at` con fecha | Poner `published_at = NULL`. El relay la republica con **el mismo `eventId`**. |
| Ya no existe (la borró la limpieza) | Reinsertarla con el mismo `eventId`. |

Desde la A1.1, el reenvío también decide con qué traza sale la fila: ver la sección 12 de
`persona-8-handoff.md`.

Nunca se genera un `eventId` nuevo, así que **no hace falta pedirle a nadie que deduplique
por `correlationId`**. Lo único que se le pide a los consumidores río abajo es que toleren
una entrega duplicada del mismo `eventId`, que ya es obligatorio porque el outbox es
at-least-once por diseño.

Esto es una **propuesta, no una implementación**: necesita el relay, que es la Entrega C.
**Persona 4, es la que más lo usa: decime si te cierra antes de que lo dé por cerrado.**

---

## 4. Patrón de rechazo de negocio

> **Cerrado en el sprint 2 (A0.3).** Holds y liquidación ya lo cumplen y lo prueban contra
> MySQL real; la reversión de monedas también lo cumple desde F0.1, aunque sin un rechazo
> forzado después de una escritura (F1.2). El estado vigente está en la sección 10 de
> `persona-8-handoff.md`. Lo que sigue es la propuesta original de la Entrega A.

Personas 4, 6 y 7 tienen el mismo problema: un colaborador lanza una excepción de negocio y
hay que publicar un rechazo, registrar el mensaje y confirmar el consumo, sin reintentos.
Pero si esa excepción atravesó un método transaccional que se unió a tu transacción, la
transacción puede quedar marcada para rollback aunque vos captures la excepción. El rechazo
escrito ahí se pierde en el rollback o hace fallar el commit.

El patrón previsto, **todavía no implementado ni verificado**:

1. Intento de negocio en una transacción: `registerIfAbsent` → lógica → outbox → commit.
2. Si lanza una excepción que tu dominio declaró como rechazo de negocio, esa transacción
   se revierte entera (tampoco queda el registro de idempotencia).
3. En una **transacción nueva e independiente**: `registerIfAbsent` del mismo `eventId`. Si
   da 1, escribir el rechazo en outbox y, si el mensaje es un comando, guardarlo con
   `saveResultPayload`. Si da 0, otro consumidor ya lo resolvió: reenviar su respuesta.
4. Commit de esa segunda transacción y recién entonces confirmar el consumo.
5. Cualquier otra excepción es fallo técnico: no se confirma el consumo, se reintenta.

Qué excepciones son rechazo de negocio lo decide cada dueño. No marco excepciones ajenas
con tipos míos ni toco las clases comunes de persona 1.

**Va con el resto de la infraestructura de Kafka (Entrega D). Hasta entonces, el
comportamiento real de rollback-only de Spring no está verificado contra el motor real, así
que no lo den por cerrado.**

---

## 5. Mapa de propiedad de archivos

Todo lo siguiente es de persona 8. Bajo `src/main/java/ar/edu/utn/frc/tup/p4/`:

| Directorio | Archivos |
|---|---|
| `dtos/messaging/` | `EventEnvelope.java` |
| `entity/messaging/` | `ProcessedEventEntity.java`, `OutboxEventEntity.java` |
| `repositories/messaging/` | `ProcessedEventRepository.java`, `ProcessedEventRepositoryAdapter.java`, `JpaProcessedEventRepository.java`, `JpaOutboxEventRepository.java` |
| `services/messaging/` | `OutboxEventPort.java`, `OutboxEventWriter.java`, `TopicResolver.java`, `AggregateTopicResolver.java`, `AccountingTopic.java`, `SystemActor.java` |
| `exceptions/messaging/` | `UnroutableEventException.java` |

Tests propios: `src/test/java/ar/edu/utn/frc/tup/p4/messaging/`.

**Archivos compartidos tocados**, ambos de forma aditiva:

- `pom.xml`: se agregaron **solo** dependencias de test (Testcontainers). Nada de runtime.
- `src/main/resources/application-dev.properties`: la URL ya no lleva `useAffectedRows` ni
  la zona horaria; los pone `MysqlConnectionConfig` en todos los perfiles. Ver abajo — no es
  cosmético.

**Las migraciones `V7__create_outbox_events.sql` y `V8__create_processed_events.sql` no son
mías.** Ya existían en la rama `feature/database-setup`. No escribí migraciones propias
para no duplicarlas ni divergir.

---

## 6. `useAffectedRows=true`: por qué la idempotencia depende de un flag del driver

En MySQL Connector/J el valor por defecto es `false`. Con ese valor el driver pide al
servidor filas **encontradas** en vez de **afectadas**, y un `ON DUPLICATE KEY UPDATE` que
no cambia ningún valor devuelve **1 en lugar de 0**.

Es decir: `registerIfAbsent` **nunca devolvería 0**, todos los duplicados se procesarían
como si fueran nuevos, y la idempotencia de todo el microservicio quedaría desactivada sin
que nada falle. Ningún test que solo verifique "no explota" lo detecta.

Hay un test que lo fija (`theDriverFlagIsLoadBearing`): abre una conexión al mismo MySQL
**sin** el flag y comprueba que el duplicado responde 1.

El flag ya no depende de la URL: lo agrega `MysqlConnectionConfig` a cualquier pool de MySQL, en todos los perfiles (en prod la URL entera sale de `SPRING_DATASOURCE_URL` y nada obligaba a que lo trajera). Además `MysqlConnectionGuard` prueba al arrancar que un duplicado responda 0 y que la sesión esté en UTC; si no, el servicio no levanta. `MysqlConnectionGuardTest` cubre los tres casos: pool bien configurado aunque la URL
no traiga el flag, arranque frenado sin el flag y arranque frenado con la sesión fuera de UTC.
La sesión en UTC también hace que `created_datetime` (que pone MySQL) y el `timestamp` del
sobre coincidan sin depender de la zona horaria del servidor.

**El flag cambia el conteo de filas de todos los DML de esa conexión**, no solo el nuestro.
Si tu código depende de cuántas filas devolvió un `UPDATE`, ahora son las realmente
modificadas, no las encontradas. Es el comportamiento correcto, pero conviene saberlo.

---

## 7. Cómo correr las pruebas

```bash
docker compose -f .compose/docker-compose.yml up -d   # MySQL local para el perfil dev
./mvnw verify                                          # tests + Checkstyle + PMD
```

**Los tests de mensajería necesitan Docker corriendo.** Levantan MySQL 8 real con
Testcontainers, con las migraciones de Flyway aplicadas y `ddl-auto=validate`.

No es un capricho: `ON DUPLICATE KEY UPDATE` es sintaxis MySQL, el 1/0 depende del driver y
la carrera entre dos consumidores se resuelve en el índice de la base. H2 no puede demostrar
ninguna de las tres cosas y un mock, menos.

| Test | Qué demuestra |
|---|---|
| `ProcessedEventRepositoryTest` | Escenarios A del plan: 1/0, el duplicado no pisa nada, rollback sin fantasmas, dos hilos con un solo ganador, y el flag del driver |
| `OutboxEventWriterTest` | Escenarios B: fila pendiente, rollback, unicidad de `event_id`, y que `append` fuera de transacción falla |
| `AggregateTopicResolverTest` | Escenario C.19: cada dominio resuelve a su tópico, y un agregado puede ir a dos |

---

## 8. Pendientes: lo que NO está cerrado

| Pendiente | Responsable | Condición |
|---|---|---|
| Valor de `created_user` cuando no hay persona detrás | Equipo | Hoy es `00000000-...-0000`, centralizado en `SystemActor`. **Provisorio.** Afecta a todas las tablas, no solo a las nuestras. |
| Tópico de entrada de la reversión de BackOffice | Persona 2 + BackOffice | Propuesto `accounting.ledger.commands`, sin confirmar |
| Reenvío de respuestas (apartado 3) | Persona 4 | Propuesta a validar; necesita el relay |
| Política de reintentos y Dead Letter Topic | Persona 8 | Entrega D |
| Despacho común para `market.orders.events` | Personas 3 y 5 | Entrega D. Hoy **no** hay mecanismo: si cada una pone su listener con el mismo grupo de consumidores, cada mensaje llega a una sola. **No conecten transporte real hasta que esté.** |
| Broker de Kafka en el entorno común de pruebas | Persona 7 | Sin decidir. Ver abajo. |
| Checkstyle y PMD se contradicen entre sí | Equipo | **Les va a pasar a todos.** Checkstyle exige un `@param` por parámetro; PMD (`CommentSize`) limita cada comentario a 6 líneas y 80 caracteres. Un método de 4 parámetros con retorno no se puede documentar: son 7 líneas. El `createHold` de persona 4 tiene 6 parámetros y el `createItemInstance` de persona 5 tiene 8. Lo esquivé con objetos parámetro y clases Lombok en vez de records (un record de 6 componentes también choca), pero es un parche. **No toqué `.code_quality/pmd_rules.xml`: subir `maxLines` es una decisión del equipo, no mía.** |
| Flyway no corre antes de Hibernate en el contexto de test | Persona 8 | Con `@SpringBootTest` + `@ServiceConnection` y `ddl-auto=validate`, el contexto falla con *missing table* porque el `flywayInitializer` no llega a tiempo. En el arranque normal de la app **sí** se respeta el orden (verificado). Lo resolví corriendo las migraciones a mano en la clase base de test |
| Los triggers de auditoría anulan la limpieza del outbox | FColombe + equipo | `V10` deja 2 filas en `outbox_events_audit` por evento. El job diario purgará `outbox_events`, pero el espejo crece para siempre |
| CI no corre tests en PR a `develop` | Infra | `verify.yml` dispara solo en PR a `main` y `release/**` |
| Falta `spring.application.name=accounting-service` | Persona 1 | El `CLAUDE.md` lo pide para Eureka |

### Coordinación con persona 7 (apartado 16 del plan)

El entorno común de pruebas es tuyo, no mío. Lo que aporto y lo que necesito decidir:

- **Aporto** la configuración de Testcontainers con MySQL 8 real y las migraciones de
  Flyway, ya funcionando. Es reutilizable para cualquier módulo que necesite el motor real.
- **Falta decidir juntas** si el entorno común necesita además un broker de Kafka real en
  contenedor para probar consumo de punta a punta, o si alcanza con que cada una verifique
  sus tablas de negocio más `outbox_events` / `processed_events` contra el motor real, sin
  pasar por el broker. **No lo decido sola.**
- **Hay un costo que hay que mirar entre las dos:** al nombrar los tests `*Test` corren en
  el `./mvnw verify` de todo el mundo, así que hoy **el build completo requiere Docker**. Si
  preferís separarlos (Failsafe, o un perfil), lo cambio.
