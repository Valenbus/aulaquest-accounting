# Handoff — Persona 8: mensajería, idempotencia y outbox

Actualizado el 04/10/2026: alineado con `contratos-kafka` v5 (Skill Hub, Tema 11) y probado contra el bus de la plataforma. Ver sección 3.

> **Cambio del 11/10/2026:** el contrato vigente es `contratos-kafka` v8. El sobre y el payload viajan en snake_case (`event_id`, `student_id`), y Accounting publica y lee solo esa forma, sin alias. Donde este documento nombra un campo en camelCase (`eventId`, `correlationId`) o dice v5, vale la regla de `CLAUDE.md`, "Mensajería".

| Entrega | Qué trae | Estado |
|---|---|---|
| **A** — contratos | Idempotencia y puerto de outbox | PR **#10** hacia `develop` |
| **C** — relay y limpieza | El relay del outbox y el job de purga | PR **#11** hacia `develop` |
| **D1** — transporte | Kafka, reintentos y Dead Letter Topic | PR **#11**, junto con C |
| **D2** — despacho común | Validación del sobre de entrada, despacho por tópico y `eventType`, adaptadores de los handlers existentes | PR apilado sobre #37 |

**Build:** `./mvnw verify` → 51 tests, 0 fallos, 0 violaciones de Checkstyle, PMD limpio.
**Smoke:** app real contra MySQL y Kafka del compose; el relay `@Scheduled` publicó solo en
~2 s y el mensaje llegó al broker con el formato acordado. Superficie web verificada con
Playwright, 7/7.

---

## 1. Lo que el equipo ya puede usar

Dos interfaces. Las inyectás y listo.

```java
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
```

| Operación | Qué hace |
|---|---|
| `registerIfAbsent(eventId, eventType, sourceService)` | **1** si es nuevo, **0** si ya se procesó. Nunca lanza por duplicado |
| `saveResultPayload(eventId, resultPayload)` | Guarda la respuesta de un comando ya registrado |
| `findResultPayload(eventId)` | Recupera la respuesta de un mensaje reentregado |
| `OutboxEventPort.append(OutboxMessage)` | Encola un evento en tu transacción. No publica: eso es del relay |
| `OutboxEventPort.resend(OutboxMessage)` | Vuelve a encolar una respuesta ya escrita, **con su mismo `eventId`**, para un comando que llegó repetido (ver "Comando repetido" más abajo) |

Las dos **exigen una transacción ya abierta** (`Propagation.MANDATORY`). Llamarlas fuera
falla con `IllegalTransactionStateException`. Es a propósito: si el registro de idempotencia
commiteara aparte del cambio de negocio, un rollback dejaría el mensaje marcado como
procesado y el efecto perdido.

### Secuencia estándar de cualquier consumer

En un tópico compartido **no escribas `@KafkaListener`**: implementá `InboundEventHandler` y el
despacho común te entrega tus `eventType` con el sobre ya validado (sección 2). Adentro de
`handle`, la secuencia es esta:

```java
@Transactional                                   // 1. abrir la transacción
public void handle(InboundEvent command) {

    // 2. idempotencia PRIMERO, antes de tocar nada
    if (processedEvents.registerIfAbsent(
            command.eventId(), command.eventType(), command.producer()) == 0) {
        return;   // ya procesado
    }

    // 3. tu lógica de negocio
    CoinHold hold = holdTransactionService.createHold(...);

    // 4. el evento de salida, en esta misma transacción
    outboxEventPort.append(OutboxMessage.builder()
            .eventId(UUID.randomUUID().toString())
            .aggregateType("COIN_HOLD")              // resuelve el tópico
            .aggregateId(hold.getId())
            .partitionKey(studentId + ":" + courseId)
            .eventType("HOLD_CREATED")
            .payload(payloadJson)                    // JSON crudo, contenido tuyo
            .build());

    // 5. si es un comando que debe respuesta, guardala
    processedEvents.saveResultPayload(command.eventId(), payloadJson);

    // 6. commit  → 7. recién ahí se confirma el offset. Nunca antes.
}
```

### Comando con respuesta: usá `CommandReplyProcessor`

Si el mensaje es un **comando** que espera respuesta, no armes la secuencia de arriba a mano:
usá `CommandReplyProcessor` (`services/messaging`, #93). Hace las dos transacciones del patrón
de rechazo (sección 10), escribe la respuesta en el outbox, la guarda como `StoredCommandReply`
(`eventId`, `eventType`, `aggregateType`, `aggregateId`, `partitionKey` y `payload`) y, ante una
reentrega, la reenvía sin volver a ejecutar nada. Vos aportás solo lo de tu dominio:

```java
commandReplies.process(new InboundCommand(eventId, eventType, producer), new ReplyingCommand() {
    @Override
    public OutboxMessage apply() {                  // dentro de la transacción del intento
        Hold hold = holdService.createHold(...);    // un rechazo de negocio se lanza como
        return replyOf(hold);                       // CommandRejectedException (o una subclase)
    }

    @Override
    public OutboxMessage rejectionReply(CommandRejectedException rejection) {
        return rejectionOf(rejection);              // dentro de la transacción del rechazo
    }
});
```

Un comando sin rechazos de negocio (equipar y desequipar) pasa solo `apply`, como lambda.
`process` devuelve cómo terminó (`APPLIED`, `REJECTED`, `RESENT` o `NOT_RESENT`), para que
escribas tu línea de auditoría. Lo usan holds y equipar/desequipar. La reversión de monedas
tiene todavía su propia copia del flujo y no se migra: pasa a un endpoint REST
(tpi-backoffice#112).

**No lo llames dentro de una transacción.** Abre las suyas y falla de entrada
(`IllegalTransactionStateException`) si ya hay una abierta: dentro de una transacción externa el
rechazo se uniría a un intento ya marcado para revertirse y el comando nunca se contestaría.

### Comando repetido: reenviar la respuesta guardada

Si `registerIfAbsent` devuelve **0** y el mensaje es un **comando**, no se descarta en silencio
ni se vuelve a ejecutar la lógica: `CommandReplyProcessor` lee la respuesta guardada y la reenvía
con `OutboxEventPort.resend`, con el **mismo `eventId`** con el que salió. No escribe nada más en
la base salvo la fila del outbox.

`resend` es una sola sentencia (`INSERT ... ON DUPLICATE KEY UPDATE published_at = NULL`):

- si la fila sigue en `outbox_events`, la deja pendiente otra vez y el relay la vuelve a mandar;
- si la limpieza ya la borró, la reinserta con el mismo `eventId` y el mismo payload;
- si todavía no se había publicado, no cambia nada.

`HoldCommandsMySqlIntegrationTest` cubre la fila ya publicada y la purgada, e
`ItemEquipRedeliveryMySqlIntegrationTest` la reentrega de equipar, que antes terminaba en el DLT
porque escribía la respuesta otra vez con `append`.

Por qué el mismo `eventId` y no uno nuevo: el receptor deduplica por `eventId`
(`contratos-kafka` §8). Si ya procesó la respuesta, la descarta; si nunca le llegó, la
procesa. Así Mercado y BackOffice no necesitan deduplicar por otro campo.

Dos cosas a tener en cuenta:

- Una respuesta reenviada puede llegar **después** de eventos más nuevos de la misma cuenta, porque
  se rearma la fila original. No la uses como "estado actual": para eso está la consulta del recurso.
- Si el comando está registrado pero no hay respuesta guardada, o la guardada está incompleta o
  no se puede leer, es una inconsistencia: no se resuelve recalculando. Es un fallo técnico, que
  sigue los reintentos y termina en el DLT. Una respuesta guardada con la forma vieja (sin
  `aggregateType`, de antes de guardar la respuesta entera) no se reenvía: queda un `WARN`.

**No uses `kafkaTemplate` directamente.** Publicar desde un caso de uso rompe la atomicidad
entre el cambio de negocio y su evento, que es justamente lo que el outbox existe para
garantizar.

### Lo que ya viene resuelto y no tenés que configurar

- **Grupo de consumidores:** `tema-08-accounting-service-group`, uno solo para todo el servicio.
- **Confirmación de offset:** `ack-mode=RECORD`, o sea después del commit de tu transacción.
- **Reintentos y DLT:** los heredás del `DefaultErrorHandler` común. 3 intentos con 2000 ms
  entre cada uno y después `<tópico>.DLT`.
- **`@EnableScheduling`:** ya está habilitado. Personas 4 y 6 no necesitan agregarlo para
  sus `HoldExpirationScheduler` y `LifeHoldExpirationScheduler` (este último se eliminó
  después con la #97: los life holds ya no vencen por tiempo).

---

## 2. Cómo conectar tu consumer (D2)

**La regla corta: un solo listener por tópico.** Dos `@KafkaListener` del mismo grupo sobre un
tópico se reparten las particiones y cada uno pierde eventos. Los tópicos compartidos los
escucha un único `InboundEventsListener`; cada dominio registra lo suyo con un
`InboundEventHandler`:

```java
@Component
@ConditionalOnProperty(name = "app.<tu-dominio>.enabled", havingValue = "true")
public class MiInboundHandler implements InboundEventHandler {
    public String topic() { return InboundTopic.MARKET_EVENTS.topicName(); }
    public Set<String> eventTypes() { return Set.of("LIFE_PURCHASE_CONFIRMED"); }
    public void handle(InboundEvent event) { /* leer event.payload() y llamar a tu caso de uso */ }
}
```

- El despacho **ignora y confirma** los `eventType` que nadie registró (de otros equipos, o los
  nuestros que vuelven por `accounting.events`), sin validarlos ni mandarlos al DLT.
- A los tuyos les valida el sobre: `eventId` UUID, `eventVersion` entero 1, `producer`, `payload`
  objeto. Si falla, `MalformedInboundEventException` y directo al DLT. Si tu payload no se puede
  leer, lanzá la misma excepción.
- La idempotencia y la transacción siguen siendo tuyas, dentro de `handle`.
- El listener solo se suscribe a los tópicos con algún handler activo, y está **apagado por
  defecto** (`accounting.messaging.consumers-enabled`). Dos handlers para el mismo par tópico +
  `eventType` frenan el arranque.

| Quién | Qué ya está conectado | Qué falta |
|---|---|---|
| **1** — cuentas | `courses.events` y `administration.events` (PAR-12) van con sus propios listeners (#36), porque tienen un dueño único | — |
| **2** — monedas | `COIN_LEDGER_REVERSAL_REQUESTED` en `accounting.events` | Nada de código: la respuesta sale al outbox desde F0.1. Falta la prueba contra un broker real (F1.2) |
| **3** — vidas | `LIFE_PURCHASE_CONFIRMED` en `market.events` (`LifePurchaseConfirmedInboundHandler`, #86) | Que Mercado escuche `LIFE_PURCHASE_REJECTED` en `accounting.events` |
| **4** — coin_holds | Los cuatro `HOLD_*_REQUESTED` en `accounting.events`, prendidos (`app.holds.commands.enabled=true`, N1.1) para la compra directa, con el reenvío de `CommandReplyProcessor`, y probados contra un broker real (`HoldCommandsKafkaIntegrationTest`) | Las subastas y la liberación por orden quedan para el sprint 3 (Mercado no implementa subastas hasta entonces) |
| **5** — inventario | `ITEM_CONFIRMED` en `market.events`; `ITEM_EQUIP_REQUESTED` / `ITEM_UNEQUIP_REQUESTED` en `accounting.events` | — |
| **6** — life_holds | — | Reserva en `challenges.events`: un `InboundEventHandler` |
| **7** — liquidación | `CHALLENGE_COMPLETED` / `CHALLENGE_ABORTED` en `challenges.events` (`ChallengeEventsInboundHandler`, #30) | Desde el 11/10 el lector acepta solo snake_case (`contratos-kafka` v8). Motor publica camelCase en su `develop` (tpi-engine-challenge#202): hasta que migre, sus cierres van al DLT. Probado contra el bus de la plataforma el 04/10. Lo que queda con Motor (su skill del Skill Hub y que escuchen `LIQUIDATION_REJECTED`) está en `CLAUDE.md`, Pendientes |

La carrera entre `createHold` y la baja de cuenta está resuelta (PR #251; ver `CLAUDE.md`,
Pendientes, "Liberación de holds de monedas por baja de cuenta").

Para todos: en la plataforma el listener común va prendido por defecto (`KAFKA_CONSUMERS_ENABLED`,
`true` en `.tpi/platform/docker-compose.yml`). Los tests siguen usando el broker de
Testcontainers, que crea los tópicos solo; el bus de la plataforma no.

---

## 3. Convención de tópicos

> **Fuente de verdad: la skill `contratos-kafka` v5 del Skill Hub** (dueño: Tema 11), copia en
> `.skill-hub/contratos-kafka.md`. Reemplaza al KAFKA.pdf y a la convención anterior de un par
> `accounting.<dominio>.commands|events` por dominio interno.

**Un dominio = un tópico.** Accounting tiene uno solo: **`accounting.events`** (+
`accounting.events.DLT`). Por ahí sale todo lo que publicamos y ahí llega todo lo dirigido a
nosotros: los comandos de Mercado (holds), BackOffice (reversión) y Roadmap (equipar). El hecho
se distingue por `eventType`.

| Qué | Valor |
|---|---|
| Tópico propio | `accounting.events` y `accounting.events.DLT` |
| Sobre | `eventId`, `eventType`, `eventVersion` (entero 1), `timestamp` (texto ISO-8601 UTC), `producer`, `payload`, en ese orden |
| `producer` | `tema-08-accounting-service` (`accounting.messaging.producer`) |
| Grupo | `tema-08-accounting-service-group` |
| Key | `studentId:courseId` (la `partition_key` del outbox) |
| Serialización | `StringSerializer` / `StringDeserializer`, sin headers de tipo |
| Reintentos | 3 intentos, 2000 ms fijos, después `<tópico>.DLT` |

**Estado del bus (2026-10-04).** `accounting.events` y `accounting.events.DLT` existen: Tema 11
los sumó a `event-bus/init-topics.sh`. Si algún día falta un tópico, el relay no publica y
`KafkaTopicCheck` lo avisa con un log `CRITICAL` que lo nombra.

**Probado en la plataforma el 04/10** (mesh con el jar de `develop` en `6ef81f2`):
- El grupo `tema-08-accounting-service-group` leyó los 48 mensajes que había en `challenges.events`.
  Ignoró los 47 de Práctica, que son tipos que no atendemos. El `CHALLENGE_COMPLETED` de Motor,
  de una cuenta que no existe, terminó en un `LIQUIDATION_REJECTED` (`ACCOUNT_NOT_FOUND`) en
  `accounting.events`, con key `studentId:courseId` y `correlationId` = el `eventId` de Motor.
- Un `COIN_LEDGER_REVERSAL_REQUESTED` sin `eventVersion`, publicado a propósito, llegó a
  `accounting.events.DLT` sin reintentos y con la key y el valor originales (A0.4).

**Probado en la plataforma el 06/10** (mesh con el jar de `develop` en `f0ca0a14`, que trae la traza
por Kafka, el tracer de S2, la auditoría del DLT y las métricas de mensajería):
- Se publicó a propósito en `accounting.events` un `COIN_LEDGER_REVERSAL_REQUESTED` sin
  `eventVersion`, con el header `traceparent` y `producer` `tema-08-accounting-service-prueba`.
- Llegó a `accounting.events.DLT` sin reintentos (`accounting_messaging_inbound_total{result="malformed"}`
  en 1), con causa `MalformedInboundEventException` y el header `traceparent` idéntico al enviado.
- El `WARN` del DLT y la línea `EVENT_SENT_TO_DLT` de `accounting.audit` salieron con el `traceId`
  y el `spanId` de ese `traceparent`. La auditoría trae `actorType=SYSTEM`, el `eventId` como
  referencia, `reason=MALFORMED`, el `eventType` y el `producer` declarado.
- `accounting_messaging_dlt_total{topic="accounting.events",reason="malformed"}` pasó a 1 en
  `/actuator/prometheus` (puerto 8091).
- Efecto colateral conocido: Backoffice guarda en crudo todo `accounting.events` para sus reportes,
  así que también registró este mensaje de prueba.

**Entrantes.** Los eventos de otros dominios se leen de su tópico: `courses.events`,
`challenges.events`, `market.events`, `administration.events`. `courses.events` y
`administration.events` tienen un único dueño y su propio listener (#36). Los que comparten
varios dominios (`accounting.events`, `market.events`, `challenges.events`) van por el despacho
común: valida el sobre, ignora (y confirma) los `eventType` que no atendemos y manda al DLT solo
los que atendemos y llegan mal formados.

| Dominio | Entrante | Dueño |
|---|---|---|
| Matriculación | `courses.events` | 1 |
| Parámetros (PAR-12) | `administration.events` (`GLOBAL_CONFIGURATION_CHANGED`) | 1 |
| Reversión de monedas | `accounting.events` (`COIN_LEDGER_REVERSAL_REQUESTED`, de BackOffice) | 2 |
| Compra de vida | `market.events` (`LIFE_PURCHASE_CONFIRMED`) | 3 |
| Holds de monedas | `accounting.events` (`HOLD_*_REQUESTED`, de Mercado) | 4 |
| Inventario | `market.events` (`ITEM_CONFIRMED`); `accounting.events` (`ITEM_EQUIP_REQUESTED`, de Roadmap) | 5 |
| Reserva de vidas/ítems | `challenges.events` | 6 |
| Liquidación | `challenges.events` | 7 |

**`AggregateTopicResolver` ya no elige tópico: solo valida.** Claves registradas: `COINS_LEDGER`,
`LIVES_LEDGER`, `INVENTORY_ITEM`, `COIN_HOLD`, `LIFE_HOLD`, `CHALLENGE`. Un `aggregateType` sin
registrar hace fallar el `append` en tu propia transacción: si necesitás otro, avisame.

### Cómo mirar el DLT (sprint 2, A0.4)

**Qué llega y qué no:**
- Un mensaje de un tipo que atendemos pero mal formado va **directo**, sin reintentos
  (`MalformedInboundEventException`).
- Un fallo técnico llega después de 3 intentos con 2000 ms entre cada uno.
- Un `eventType` que no atendemos **nunca** llega: se ignora y se confirma.

**El DLT es del tópico, no nuestro.** A `challenges.events.DLT` también mandan los otros
consumidores de `challenges.events`: hoy tiene un mensaje de Roadmap. Lo nuestro se reconoce por
el header `kafka_dlt-original-consumer-group` = `tema-08-accounting-service-group`.

**Headers que agrega Spring Kafka:**

| Header | Qué dice |
|---|---|
| `kafka_dlt-original-topic`, `-partition`, `-offset` | De dónde salió el mensaje |
| `kafka_dlt-original-consumer-group` | Qué grupo no lo pudo procesar |
| `kafka_dlt-exception-fqcn` / `-cause-fqcn` | La excepción. La causa dice si fue `MalformedInboundEventException` o un fallo técnico |
| `kafka_dlt-exception-message` / `-stacktrace` | El detalle |

**Leerlo sin mover nada:**
- Un consumidor de consola **sin `--group`** usa un grupo propio y descartable: no toca los offsets
  del grupo de Accounting ni le saca mensajes.
- En la plataforma se corre adentro de la red de la mesh. `--partition` y `--offset` sirven
  para ir directo a un mensaje:

  ```bash
  MSYS_NO_PATHCONV=1 docker run --rm --network container:accounting-service-mesh apache/kafka:4.1.0 \
    /opt/kafka/bin/kafka-console-consumer.sh \
    --bootstrap-server tpi-plataforma.tail767776.ts.net:9092 \
    --topic accounting.events.DLT --from-beginning --timeout-ms 20000 \
    --property print.headers=true --property print.key=true
  ```

- En local, contra el Kafka de `.compose`:

  ```bash
  MSYS_NO_PATHCONV=1 docker exec accounting-kafka /opt/kafka/bin/kafka-console-consumer.sh \
    --bootstrap-server localhost:9094 --topic accounting.events.DLT --from-beginning \
    --timeout-ms 10000 --property print.headers=true --property print.key=true
  ```

- `MSYS_NO_PATHCONV=1` hace falta solo en Git Bash: sin eso, Git Bash reescribe `/opt/kafka/...`
  como una ruta de Windows.
- Con el DLT vacío, o cuando dejan de llegar mensajes, el consumidor termina con un
  `ERROR ... TimeoutException`. Es normal: es el fin de `--timeout-ms`, y sale con código 0.
- Para saber cuántos mensajes hay, sin leerlos, en el mismo contenedor y con el mismo
  `--bootstrap-server` (en local, `localhost:9094`):
  `kafka-get-offsets.sh --bootstrap-server localhost:9094 --topic accounting.events.DLT`.
  Devuelve una línea `tópico:partición:offset` por partición.

**Para alertar:** `accounting_messaging_dlt_total` (A1.2) cuenta cada envío al DLT por tópico y
motivo. La consulta y la alerta están en la sección 11.

**Auditoría:** cada envío al DLT deja una línea `EVENT_SENT_TO_DLT` en `accounting.audit`, con el
`eventId`, el `eventType`, el `producer` y el motivo, y con la traza del mensaje. El actor es
siempre `SYSTEM` (lo manda Accounting); el `producer` va como detalle porque es lo que el mensaje
declara, sin verificar. Se encuentra con `docker logs accounting-service | grep ' : EVENT_SENT_TO_DLT '`.
Lo que no se pudo leer sale como `-`.

**Reprocesar:** todavía no hay una herramienta. Si el mensaje llegó mal formado, lo corrige y lo
vuelve a mandar quien lo produjo, con un `eventId` nuevo. Si fue un fallo técnico, se vuelve a
publicar el mismo mensaje una vez arreglada la causa: el intento que falló no dejó registrada la
idempotencia, así que se procesa como nuevo.

---

## 4. Quién tiene que revisar

### Revisora principal: **persona 4**

El plan de persona 8 lo pide explícitamente, y es quien más usa todo esto. Tres cosas
concretas:

1. **El flujo de reenvío de respuestas.** Ya está implementado como `OutboxEventPort.resend`
   (sprint 2, A0.1): se guarda en `result_payload` el `eventId` con el que salió la respuesta y,
   ante una reentrega, se rearma la fila del outbox (o se reinserta si se purgó) con ese mismo
   `eventId`. No hace falta que Mercado, Motor ni BackOffice deduplique por `correlationId`.
   Lo usan los comandos que reenvían una respuesta guardada: holds y equipar/desequipar, por
   `CommandReplyProcessor` (#93), y la reversión de monedas (F0.1), con su propia copia hasta
   que pase a REST. Equipar y desequipar escribían la respuesta repetida con `append` y el
   mismo `eventId`, el `INSERT` chocaba con `UNIQUE(event_id)` y el comando terminaba en el DLT:
   eso quedó resuelto en #93.
2. Que `accounting.events` te alcance para los seis eventos de salida de holds (los distingue el `eventType`).
3. Que `append(OutboxMessage)` no te moleste en tus cuatro listeners.

### Revisiones puntuales

| Quién | Qué mirar |
|---|---|
| **Persona 1** | `SystemActor.SYSTEM_USER_ID` es hoy un UUID nulo **provisorio**. Es el `created_user` cuando no hay persona detrás, y aparece en *todas* las tablas, no solo en las mías |
| **Persona 7** | El build ahora necesita Docker con **dos** contenedores, MySQL y Kafka. Si preferís separar los tests de integración (Failsafe o un perfil), lo cambio. Y falta decidir si el entorno común lleva broker real |
| **@FColombe** | Los triggers de `V10` dejan dos filas en `outbox_events_audit` por evento. El job purga `outbox_events` pero el espejo crece igual: **la limpieza no resuelve el crecimiento real** |
| **Personas 3 y 5** | Confirmen qué `eventType` de `market.events` atiende cada una, para dimensionar el despacho de D2 |
| **Personas 6 y 7** | Lo mismo para `challenges.events`, que ahora comparten |

---

## 5. Hallazgos que afectan a todo el equipo

**El `application.properties` de test tapa al de main.** `src/test/resources/application.properties`
gana en el classpath de test, así que lo que pongas en `src/main/resources/application.properties`
**no se está probando**. A mí me mordió con la serialización de Kafka: los tests corrían con
un formato distinto del de producción y nada fallaba. Moví el formato de cable a código. Pero
el problema es general y le va a pasar a cualquiera.

**Checkstyle y PMD se contradicen.** Checkstyle exige un `@param` por parámetro; PMD limita
cada comentario a 6 líneas. **Un método de 4 parámetros con retorno no se puede documentar.**
El `createHold` de persona 4 tiene 6 parámetros y el `createItemInstance` de persona 5 tiene
8. Lo esquivé con objetos parámetro y clases Lombok en vez de records, pero es un parche.
**No toqué `.code_quality/pmd_rules.xml`:** subir `maxLines` es decisión del equipo.

**La CI no corre tests en PR a `develop`.** `verify.yml` solo dispara en PR a `main` y
`release/**`. Hoy el único control real es `./mvnw verify` local.

**En Spring Boot 4 las autoconfiguraciones viven en módulos aparte.** `spring-kafka` a secas
no trae `KafkaTemplate`; hace falta `spring-boot-starter-kafka`. Lo mismo aplica a Flyway y
otros. Si agregás una librería y "no aparece el bean", es probablemente esto.

---

## 6. Tres bugs de contrato que encontraron los tests

Vale la pena contarlos porque ninguno habría fallado de nuestro lado: habrían roto a los
consumidores en silencio.

**`useAffectedRows=true` en la conexión.** En MySQL Connector/J el default es `false`: el
driver informa filas *encontradas* en vez de *afectadas*, y un `ON DUPLICATE KEY UPDATE` que
no cambia nada devuelve **1 en vez de 0**. `registerIfAbsent` nunca daría 0 y la idempotencia
de todo el microservicio quedaría desactivada sin que nada falle. El flag no va en la URL: lo
agrega `MysqlConnectionConfig` en todos los perfiles, y `MysqlConnectionGuard` frena el
arranque si un duplicado no responde 0 o si la sesión de MySQL no está en UTC.

**El `timestamp` salía como número epoch.** `1.790174130546101E9` en vez de
`2026-09-19T20:22:00Z`. Es el default de Jackson para `OffsetDateTime`.

**El `payload` habría salido como string escapado** en vez de objeto anidado. Cada consumidor
tendría que parsear dos veces.

Los tres tienen ahora un test que los fija.

---

## 7. Estado de la integración

`develop` ya tiene el esquema MySQL con Flyway (PR #9, de FColombe). Lo que falta para
desbloquear al resto **no es nuestro**: es que entre persona 1. Todas las tablas cuelgan de
`student_accounts.id`, así que hasta que su modelo de cuenta esté en `develop`, las personas
2 a 6 no tienen sobre qué construir. **Es el único merge realmente urgente.**

### Secuencia del equipo

| Ola | Quiénes | Depende de |
|---|---|---|
| **0 — hecha** | 1 y 8 | Nada |
| **1 — paralelo** | 2, 3, 5 | 1 y 8 |
| **2 — paralelo** | 4, 6 | 4←2 · 6←3 y 5 |
| **3** | 7 | 2, 3, 5, 6 |
| **4 — cierre** | 1 (baja de cuenta) | 4, 5, 6 |

**Camino crítico: 1 → 3 → 6 → 7.** Persona 3 es la que menos conviene postergar: bloquea a
6, que bloquea a 7. Es la dependencia menos obvia del reparto, porque "vidas" suena
independiente y no lo es.

> El plan detallado de persona 8 lo tengo completo; de las personas 2 a 7 no vi los suyos.
> Esta secuencia sale de cruzar el reparto del equipo con el modelo funcional, así que cada
> dueño debería confirmar su fila.

---

## 8. Pendientes abiertos

| Pendiente | Responsable |
|---|---|
| Valor de `created_user` cuando no hay persona detrás | Equipo / persona 1 |
| Reenvío de respuestas: implementado (`OutboxEventPort.resend`) y usado por holds y equipar/desequipar (`CommandReplyProcessor`) y por la reversión de monedas | Hecho (F0.1 para monedas, N0.2 para holds, #93 para el flujo común y equipar) |
| Crear en el bus `accounting.events` y `accounting.events.DLT` | Hecho: Tema 11 los sumó a `event-bus/init-topics.sh` |
| Confirmar con T11, Mercado, BackOffice y Roadmap que los comandos dirigidos a Accounting viajan por `accounting.events` (§1.2 de `contratos-kafka`) | Personas 2, 4 y 5 |
| Corregir lo que `contratos-kafka` dice de `accounting.events` (key, fila del §3, catálogo de pagos) y responder por `traceparent` | Hecho por T11 en el `develop` de `tpi-notifications` (01/10, tpi-notifications#56; el pedido fue el issue #53. El 03/10 la #67 movió Accounting al §4.6): key `studentId:courseId`, §4.6 que apunta a nuestro AsyncAPI y `traceparent` permitido como header de texto. Falta que llegue al Skill Hub, que sigue en v5 |
| Despacho común para los tópicos compartidos | Hecho (D2). Conectados los handlers de las personas 3 (#86) y 7 (#30); falta el de la persona 6 (reserva por evento, propuesta) |
| Nombres viejos de tópicos de entrada (`course-events`, `market.orders.events`, `challenges.reservations`, `challenges.resolutions`) en `accounting-modelo.md` y en los docs de las personas 3 y 6 | Cada dueño del doc |
| Nombre de la variable del broker: `tpi-system-compose` inyecta `KAFKA_SERVERS` y el README de T11 documenta `KAFKA_BOOTSTRAP_SERVERS`. Accounting lee las dos, pero conviene que las plataformas unifiquen | T11 y quien mantiene `tpi-system-compose` |
| Apagar `KAFKA_AUTO_CREATE_TOPICS_ENABLE` en `.compose` para que dev se comporte como el bus real | Hecho (A0.5): los tópicos los crea `accounting-kafka-init` con `.compose/init-topics.sh`. Si se usa un tópico nuevo, se suma ahí |
| Patrón de rechazo de negocio: cerrado (sección 10). Holds, liquidación y reversión de monedas ya lo cumplen | Hecho (F0.1 para monedas) |
| DLT para mensajes mal formados | Hecho (D2): `MalformedInboundEventException`, sin reintentos. Probado en la plataforma el 04/10 (A0.4) y el 06/10 con traza, auditoría y métrica (sección 3) |
| Comandos de holds en la plataforma | Holds (Nacho): prendidos para la compra directa (`app.holds.commands.enabled=true`, N1.1), con el reenvío de `CommandReplyProcessor` (#120, mergeada después de que Mercado confirmara el despliegue de sus #88, #95 y #103). Subastas en el sprint 3 |
| Dos contenedores para correr el build | Persona 7 |
| Triggers de auditoría vs purga del outbox | FColombe + equipo |
| CI sin tests en PR a `develop` | Infra |
| Checkstyle vs PMD | Equipo |
| `spring.application.name=accounting-service` para Eureka | Persona 1 |
| `administration.events` volvió al bus de la plataforma el 09/10 (`tpi-system-compose` `c1333c64`), después de que Plataforma y Tema 11 lo sacaran el 05/10. En la mesh el tópico existe otra vez y `AdministrationEventsListener` vuelve a recibir los cambios de PAR-12 (antes solo quedaba la carga por Gateway al arrancar). Lo que sigue abierto es la divergencia: el `init-topics.sh` de Tema 11 todavía no lo lista (su `develop`, `aa3325da`) | Pedirle a Tema 11 que lo vuelva a listar o que confirme el tópico de BackOffice (tpi-accounting#136, y revisar la HU67 que se cerró con esto como bloqueo externo). `ADMINISTRATION_EVENTS_TOPIC` ya hace configurable el nombre: un cambio de tópico no toca código |
| Nadie publica `COIN_LEDGER_REVERSAL_REQUESTED`: BackOffice no lo implementa, porque no está en el PRD, y pidió salir del contrato (tpi-backoffice#112, tpi-accounting#136). En el AsyncAPI 1.5.0 queda sin productor y en retiro | **Bloqueo externo:** BackOffice. Monedas (Flor) decide si la reversión se apaga con un flag o pasa a REST |

---

## 9. Llamar a otro servicio por el Gateway (sprint 2, A0.2 y A0.2b)

Cuando Accounting necesita una respuesta de otro servicio para seguir, la llamada es **sincrónica y siempre por el Gateway**, nunca por Eureka ni directo al otro micro. Para eso está el puerto `GatewayClient`, que tiene dos métodos:

```java
import ar.edu.utn.frc.tup.p4.services.gateway.GatewayClient;
import ar.edu.utn.frc.tup.p4.services.gateway.ServiceTarget;

// B1: PAR-12 al arrancar. No hay ninguna persona detrás: token de servicio.
LifeParameter par12 = gatewayClient.get(ServiceTarget.BACKOFFICE_PARAMETERS,
        "/api/backoffice/parameters/{key}", LifeParameter.class, "PAR-12");

// C1: un alumno o un profesor consulta una cuenta. Accounting pregunta por ese actor
// con su token de servicio y el user_id explícito.
CohortMembership membership = gatewayClient.get(ServiceTarget.COURSES,
        "/api/course/course-cohorts/{id}/membership?user_id={userId}",
        CohortMembership.class, courseCohortId, actorId);
```

- **`get`**: siempre como servicio.
- **`getForCurrentCaller`**: elige solo, según quién llamó a Accounting (`X-Principal-Type`, el mismo que usa `GatewayIdentityFilter`):
  - si fue una **persona**, reenvía su cookie `fu_at` tal cual, sin token de servicio, y Cursos aplica los permisos de esa persona;
  - si fue un **servicio**, o no hay pedido (job o consumer), llama como servicio, igual que `get`.

### Con qué identidad se llama

- **Sin persona detrás** (B1, jobs, consumers de Kafka): **como servicio**. `ServiceTarget` dice a quién (`audience`, el `serviceId` del destino) y con qué permiso (`scope`), tal como figuran en el registro de la plataforma. Ya hay dos:
  - `BACKOFFICE_PARAMETERS`: `backoffice-service`, `backoffice.parameters.read`;
   - `COURSES`: `course-service`, `course.enrollment.read`;
   - `COURSE_PARAMETERS`: `course-service`, `course.parameters.read` (PAR-12 por cohorte, desde el 2026-10-20; `BACKOFFICE_PARAMETERS` queda sin uso con el camino de Backoffice apagado).
- **Con una persona detrás:** normalmente rige la regla de `CLAUDE.md`: su token se reenvía tal cual con `getForCurrentCaller`. C1 es una excepción explícita del contrato: membership acepta `MS` con `course.enrollment.read` y un `user_id`, por lo que Accounting usa `get` y conserva al actor como parámetro de la consulta.
- **Nunca cae al token de servicio** si llamó una persona y su cookie no llegó. Eso respondería con los permisos de Accounting en lugar de los de la persona. Falla con `CALLER_TOKEN_MISSING` y un log `ERROR`: el pedido no pasó por el Gateway (por ejemplo, un test o un proxy que le pega directo al micro), o el Gateway dejó de reenviar la cookie.
- **C1 sí se resuelve con token de servicio.** En `tpi-course`, `GET /api/course/course-cohorts/{id}/membership?user_id={userId}` admite `MS` con `course.enrollment.read`; sin `user_id`, la ruta sigue resolviendo al usuario autenticado. Contrato verificado contra `develop` el 2026-10-09.

### Token, traza y tiempos

- **Token:** se pide en `POST /api/users/public/auth/token`, uno por audiencia. Se reusa hasta 30 s antes de que venza; si dura 60 s o menos, se renueva a la mitad de su vida.
- **401 del Gateway:** si el Gateway rechaza el token, responde con tipo de problema `not-authenticated`. En ese caso se pide uno nuevo y se reintenta **una sola vez**.
- **401 del destino:** un 401 con otro cuerpo viene del servicio destino, que no acepta un token de servicio (por ejemplo, `membership` de Cursos sin `user_id`: sin ese parámetro resuelve a la persona autenticada). No se reintenta: sale como `FORBIDDEN`.
- **Traza:** cuando el trabajo actual tiene traza (un pedido HTTP, un job o, desde A1.1, un mensaje de Kafka con `traceparent`), se propagan `traceparent` (lo da el tracer: ver `docs/observability/tracing.md`) y `X-Request-Id`. La carga de PAR-12 ocurre al arrancar, sin solicitud entrante: corre en una traza propia (`par12-startup-load`), así que ese GET lleva `traceparent` pero no `X-Request-Id`.
- **Tiempos:** 2 s para conectar y 5 s para la respuesta entera, encabezados y cuerpo (`app.gateway.*`). Desde #509 el cliente es `JdkClientHttpRequestFactory`, que cuenta el plazo sobre toda la respuesta: antes contaba por cada lectura del socket, y un servicio que mandaba el cuerpo de a poco podía retener el hilo mucho más. Un corte mientras se lee el cuerpo sale como `UNAVAILABLE`, no como `BAD_RESPONSE`, se lea como texto o como JSON a un record (Jackson 3 envuelve el `IOException` del socket en `JacksonIOException`, y el convertidor en `HttpMessageNotReadableException`: se busca el `IOException` en toda la cadena). Un JSON que llega entero pero mal formado sigue siendo `BAD_RESPONSE`. El Gateway espera hasta 25 s (`GATEWAY_TIMEOUT`) y reintenta los GET una vez. Como Accounting corta a los 5 s, el reintento del Gateway solo ayuda con las fallas rápidas. Accounting no suma reintentos propios, salvo el del token.
- **Configuración:** `GATEWAY_URL`, `APP_CLIENT_ID` y `APP_CLIENT_SECRET` las inyecta el template de la plataforma. `url`, `client-id` y la ruta del token son obligatorios y tienen valor por defecto: si se configuran vacíos, el servicio no arranca. **Solo el secreto puede faltar.** Sin él, el servicio arranca y la primera llamada falla con `CLIENT_NOT_CONFIGURED`.

### Límite de llamadas y circuit breaker (#509)

Cada llamada al servicio destino (no el pedido del token) pasa por `ResilientGatewayCallGuard`, con un juego por `audience` (Cursos tiene uno, aunque se lo llame con dos scopes):

- **Límite de llamadas a la vez** (`app.gateway.max-concurrent-calls`, 20 de los 50 hilos de Tomcat, con una espera de `concurrent-call-wait`): un Cursos lento ya no ocupa todos los hilos ni frena los endpoints que no dependen de él. La que no consigue lugar falla al instante como `UNAVAILABLE` con `Retry-After: 1`.
- **Circuit breaker** (`app.gateway.circuit-*`): abre si, de las últimas 20 llamadas (con al menos 10), la mitad falla por indisponibilidad o el 80 % tarda más de 3 s. Abierto, rechaza al instante como `UNAVAILABLE` con `Retry-After` igual a `circuit-open-duration` (15 s). Después queda semiabierto: deja pasar `circuit-half-open-calls` llamadas de prueba (3) y, según cómo les vaya, cierra o vuelve a abrir. Semiabierto no tiene plazo: espera esas 3 llamadas, por eso son pocas, para que un destino que se llama poco (Backoffice, cada 5 minutos por organización) no quede así mucho tiempo con el servicio ya recuperado. Una llamada de prueba que termina con un `Error` (no una excepción) devuelve su permiso: Resilience4j solo atrapa `Exception`, y sin eso tres `Error` dejaban el circuito semiabierto para siempre, rechazando todo. El `Retry-After` de un rechazo por circuito abierto vale siempre `circuit-open-duration`: es una aproximación, la espera real puede ser menor (al final de la ventana) o distinta (semiabierto con las 3 pruebas en curso). **Solo `UNAVAILABLE` cuenta como falla:** un 403, un 404 o un cuerpo ilegible son respuestas, no una caída. Una respuesta lenta, de cualquier tipo, sí cuenta para la tasa de llamadas lentas.
- **Umbral de llamada lenta, a confirmar antes de desplegar:** 3 s es un valor de partida, no una medición. Si el p80 de Cursos bajo carga se acerca (`accounting_accounts_authorization_courses_seconds`), el circuito abre con Cursos respondiendo y durante 15 s corta las autorizaciones de docentes y los PAR-12, incluidas las altas. Se cambia sin un build con `GATEWAY_CIRCUIT_SLOW_CALL` y `GATEWAY_CIRCUIT_SLOW_CALL_RATE`.
- **Lo que ve el que llamó:** el mismo 503 `DEPENDENCY_UNAVAILABLE` de siempre, ahora con `Retry-After` y `params.retryAfterSeconds`, también cuando la falla llega envuelta en la autorización de una cuenta (`AccountAccessDeniedException`). **Excepción:** un camino HTTP que necesita PAR-12 (la consulta de vidas) responde 503 `LIFE_PARAMETERS_UNAVAILABLE`, sin `Retry-After` ni `params`, también cuando fue el guard el que no dejó salir la llamada: `GlobalExceptionHandler` arma ese error sin mirar la causa.
- **Métricas:** `accounting.gateway.requests` (por `target` y `result`, también las rechazadas: `circuit_open` y `bulkhead_full`) y `accounting.gateway.circuit.open`, con su fila "Llamadas a otros servicios" en el dashboard y la alerta `AccountingDependencyCircuitOpen`. El gauge vale 1 solo con el circuito abierto: semiabierto ya deja pasar llamadas. La alerta lo lee sobre una ventana (`max_over_time`), así que los momentos semiabiertos de una caída larga no la reinician.
- **Con un consumidor de Kafka detrás** (el alta de `courses.events` pide PAR-12): un rechazo del guard es un `UNAVAILABLE`, así que el consumidor usa la espera de una dependencia caída (`ConsumerRetryPolicy`, X-01 de #508), igual que con un timeout. Las esperas crecen (2, 4, 8, 16 y 30 s) hasta sumar `dependency-retry-max-elapsed-millis` (60 s), y recién ahí el mensaje va al DLT. Con el circuito abierto cada intento falla al instante y no ocupa un hilo esperando el timeout. A los 15 s el circuito pasa a semiabierto y los intentos siguientes vuelven a probar contra Cursos: si Cursos volvió, el mensaje se procesa sin llegar al DLT.
- **Un `ServiceTarget` nuevo** se suma a `ServiceTarget.knownTargets()`, así sus series existen desde el arranque.
- **Un cliente armado a mano** (por ejemplo, en un test) con los constructores de antes no tiene guard: `GatewayCallGuard.unguarded()`.

### Errores

Todo llega como `GatewayCallException`, con un `Reason` que el caso de uso puede manejar:

| `Reason` | Cuándo | Respuesta de Accounting si nadie la maneja |
|---|---|---|
| `UNAVAILABLE` | Timeout, conexión rechazada, corte al leer el cuerpo, 429, 502, 503 o 504; o una llamada que el guard no mandó (circuito abierto o límite lleno) | 503 `DEPENDENCY_UNAVAILABLE`, con el `Retry-After` del Gateway o del guard si lo hay |
| `CLIENT_NOT_CONFIGURED` | `APP_CLIENT_SECRET` vacío | 503 `DEPENDENCY_UNAVAILABLE` |
| `TOKEN_REJECTED` | El endpoint de tokens rechazó el cliente, el scope o la audiencia | 503 `DEPENDENCY_UNAVAILABLE` |
| `UNAUTHORIZED` | El Gateway rechazó el token dos veces (`not-authenticated`) | 503 `DEPENDENCY_UNAVAILABLE` |
| `FORBIDDEN` | 403 (por ejemplo `invalid-audience`, o la persona no tiene acceso), o un 401 del destino que pide una persona cuando se llamó como servicio | 502 `DEPENDENCY_ERROR` |
| `NOT_FOUND` | 404: el recurso no existe, o el Gateway no tiene la ruta (`route-not-found`: el destino no está en Eureka o en el allowlist) | 502 `DEPENDENCY_ERROR` |
| `BAD_RESPONSE` | Otro status, o un cuerpo que no se puede leer | 502 `DEPENDENCY_ERROR` |
| `CALLER_UNAUTHENTICATED` | En nombre de una persona: el Gateway rechazó su sesión (venció o se cerró). No se reintenta | 401 `UNAUTHENTICATED`: que vuelva a iniciar sesión |
| `CALLER_TOKEN_MISSING` | Llamó una persona y su cookie `fu_at` no llegó a Accounting | 500 `INTERNAL_ERROR`, con un mensaje genérico: el cliente no hizo nada mal y reintentar no lo arregla |

- **Para adentro:** el mensaje de la excepción va al log (`WARN`, o `ERROR` si falta configuración). Dice qué llamada falló, contra quién, con qué status y **qué revisar**. Nunca lleva el token, el secreto ni el cuerpo.
- **Para afuera:** el cliente de Accounting recibe un código estable (`DEPENDENCY_UNAVAILABLE` o `DEPENDENCY_ERROR`), que el front traduce, y un mensaje en inglés con el nombre del servicio, sin rutas ni configuración.
- **Fail-closed:** si un permiso depende de la respuesta, una falla nunca se toma como "sí".

### Estado en la plataforma

El issue https://github.com/2026-P4-BE/tpi-system-compose/issues/83 se cerró el 2026-10-02: el registro declara `backoffice.parameters.read` en los `needs` de Accounting y Identity emite el cliente de servicio con `course.enrollment.read` y `backoffice.parameters.read`. La carga inicial de PAR-12 hace un solo intento de GET al arrancar; si falla, conserva el valor local o el default hasta un evento posterior o un reinicio.

`seed-service-client-v2.sh` guarda el secreto en `secret/tpi/accounting/env` como `APP_CLIENT_SECRET` (con `kv patch`). Nuestro Vault Agent lo vuelca en `app.env` y la app lo importa (`docker-compose.vault.yml`), así que **no hay nada que descomentar**. El template de `client-secret` de `.tpi/vault/agent.hcl` no hace falta.

---

## 10. Patrón de rechazo de negocio (sprint 2, A0.3: cerrado)

La Entrega A lo dejó como propuesta sin verificar (`persona-8-entrega-a.md` §4). Los comandos con respuesta guardada usan una utilidad común desde #93, `CommandReplyProcessor` (sección 1); los eventos arman sus dos transacciones con `TransactionTemplate`. Los que lo necesitan ya cumplen la garantía, probada contra MySQL real.

### La garantía

Cuando un mensaje que atendemos termina en un rechazo de negocio:

1. **El intento se revierte entero**, incluido su `registerIfAbsent`. No queda nada de lo que escribió.
2. **El rechazo va en una transacción nueva**, que se abre recién cuando la del intento ya terminó: `registerIfAbsent` del mismo `eventId` y después:
   - si da 1, el rechazo al outbox y, si el mensaje es un comando, también `saveResultPayload`;
   - si da 0, otra entrega ya lo resolvió: un comando reenvía su respuesta guardada (`resend`, sección 1) y un evento se descarta.
3. **No hay reintentos.** El consumo se confirma después del commit de esa segunda transacción. Solo una excepción que el dominio no declaró como rechazo es un fallo técnico, y esa sí sigue el camino de reintentos y DLT.

**Por qué no alcanza con atrapar la excepción en la misma transacción:**
- Si la excepción cruzó un método `@Transactional` que se unió a tu transacción, Spring la marca como rollback-only. El rechazo que escribas después se pierde, o el commit falla con `UnexpectedRollbackException` y el mensaje termina en el DLT en vez de rechazarse.
- Si el rechazo aparece después de alguna escritura, esa escritura parcial se commitea junto con el rechazo.

### Cómo queda cada flujo

| Flujo | Dónde | ¿Cumple? | Test contra MySQL |
|---|---|---|---|
| Holds de monedas (comandos de Mercado) | `HoldCommandProcessor` sobre `CommandReplyProcessor`: `process` y `reject` | Sí. Un comando repetido reenvía su respuesta guardada; llamado dentro de una transacción abierta, falla antes de escribir | `HoldCommandsMySqlIntegrationTest`. `negativeBalanceOnConfirmRollsBackEverythingAndLeavesTheHoldPending` fuerza el rechazo **después** de escribir y comprueba que no queda ni el asiento ni el cambio del hold. `aCommandInsideTheCallersTransactionIsRefusedBeforeWritingAnything` comprueba que dentro de una transacción del llamador no se escribe nada |
| Equipar y desequipar ítems (comandos de Roadmap) | `ItemEquipRequestedHandlerImpl` sobre `CommandReplyProcessor` | No tiene rechazos de negocio: cada ítem que no puede cambiar de estado va dentro del resultado. Un comando repetido reenvía su respuesta guardada | `ItemEquipRedeliveryMySqlIntegrationTest`: la reentrega rearma la respuesta ya publicada en vez de terminar en el DLT |
| Liquidación de desafío (eventos de Motor) | `ChallengeResolutionServiceImpl`: `resolveAttempt` y `publishRejection` | Sí. `CHALLENGE_COMPLETED` es un evento, no un comando: si el rechazo ya estaba registrado, se descarta | `ChallengeSettlementRejectionsMySqlIntegrationTest`: los motivos de rechazo y las reentregas (`aRedeliveredRejectionIsNotPublishedTwice`) |
| Reserva de desafío | `POST .../challenge-reservations` | No aplica: es HTTP y el rechazo es la respuesta 404 o 409 | — |
| Reversión de monedas (comando de BackOffice) | `CoinReversalRequestHandlerImpl`: `handle`, `attempt` y `reject` | Sí (F0.1). Dos transacciones con `TransactionTemplate`; el método de entrada falla de inmediato si lo llaman con una transacción abierta | `CoinsIdempotencyAdapterMySqlIntegrationTest` (`reversalIsAppliedOnceAndRedeliveryResendsTheSameReply`, `rejectionIsSavedAndAnsweredWithoutLedgerChanges`). Ninguno fuerza un rechazo **después** de una escritura: hoy no puede pasar, porque `reverseTransaction` valida todo antes de la primera. Queda para F1.2 |
| Compra de vidas (`LIFE_PURCHASE_CONFIRMED` de Mercado, evento) | `LifePurchaseConfirmedHandlerImpl.handle` | Sí. Una cuenta inexistente o inactiva revierte el intento y publica `LIFE_PURCHASE_REJECTED` en una transacción nueva; si el rechazo ya estaba registrado, se descarta. PAR-12 no disponible sigue siendo fallo técnico. Un payload mal formado sale como `MalformedInboundEventException` desde `LifePurchaseConfirmedInboundHandler` y va directo al DLT (`persona-3-entrega-d.md`) | `LivesPurchaseIntegrationTest` (`missingAccountIsRejected`, `inactiveAccountIsRejected`, `redeliveredRejectionIsNotPublishedTwice`) y `LifePurchaseConfirmedHandlerImplTest` |

Detalle del flujo que todavía tiene algo abierto (en holds y en equipar ya no falta nada de este patrón: el reenvío lo hace `CommandReplyProcessor`, y los tests de MySQL corren sin dobles):

- **Reversión de monedas:** los tres problemas de antes se resolvieron en F0.1 (rechazo en una transacción nueva, reenvío de la respuesta guardada con el mismo `eventId` y respuesta al outbox). Lo que sigue abierto:
  - Un test contra MySQL que fuerce un rechazo **después** de una escritura. Hoy no se puede armar, porque todas las validaciones de `reverseTransaction` corren antes del primer insert; y los tests H2 tampoco lo verían, porque el doble de la cuenta no es transaccional. Va con el E2E de F1.2.
  - La prueba contra un broker real de los dos mensajes (`COIN_LEDGER_REVERSAL_REQUESTED` y sus respuestas), también F1.2. Por eso el AsyncAPI los marca `handler-only`.

### Si escribís un flujo nuevo

- Si es un comando con respuesta, usá `CommandReplyProcessor` (sección 1): implementá `ReplyingCommand` y lanzá tus rechazos como una subclase de `CommandRejectedException`. `HoldCommandProcessor` es el ejemplo con rechazos e `ItemEquipRequestedHandlerImpl` el ejemplo sin ellos.
- Si es un evento, copiá la forma de `ChallengeResolutionServiceImpl`. El método de entrada **no** lleva `@Transactional`: arma el intento con un `TransactionTemplate` y, si atrapa un rechazo, abre otro para escribirlo.
- Probalo contra MySQL con un rechazo que aparezca **después** de una escritura, y comprobá que esa escritura no quedó.

---

## 11. Métricas de mensajería (sprint 2, A1.2)

Salen por `/actuator/prometheus`, en el puerto de management (`8091`), y el Prometheus de la plataforma las toma por Eureka. Siguen la convención del plan de Bruno (S5): nombres `accounting.<dominio>.<cosa>` y tags con pocos valores posibles. El código está en `MessagingMetrics`.

| Métrica (como la ve Prometheus) | Tipo | Tags | Qué mide | Dónde se mide |
|---|---|---|---|---|
| `accounting_messaging_outbox_pending` | gauge | — | Filas del outbox sin publicar | `OutboxBacklogMetricsJob`, cada 30 s |
| `accounting_messaging_outbox_oldest_pending_age_seconds` | gauge | — | Cuánto espera la fila sin publicar más vieja; 0 si no hay | El mismo job |
| `accounting_messaging_outbox_publish_total` | counter | `result`: `published`, `transient_failure`, `rejected`, `unroutable`, `mark_failed` | Cada intento del relay de publicar una fila | `OutboxRelay` |
| `accounting_messaging_outbox_publish_lag_seconds` | timer con histograma | — | Cuánto esperó cada fila publicada, desde que se escribió hasta que quedó marcada como publicada | `OutboxRelay`, al marcarla |
| `accounting_messaging_inbound_total` | counter | `topic`; `result`: `handled`, `ignored`, `malformed`, `failed` | Cada mensaje del listener común (`accounting.events`, `challenges.events`, `market.events`) | `InboundEventsListener` |
| `accounting_messaging_inbound_duplicate_total` | counter | `event_type` | Mensajes que ya se habían procesado (`registerIfAbsent` devolvió 0) | `ProcessedEventRepositoryAdapter` |
| `accounting_messaging_dlt_total` | counter | `topic` (el original); `reason`: `malformed`, `retries_exhausted`, `rejected` (bien formado, pero rechazado de forma definitiva: `RejectedInboundEventException`, sin reintentos) | Mensajes mandados a un DLT, contados cuando el broker confirmó el envío | `DeadLetterMetricsRecoverer` |

Para leerlas bien:

- **Los gauges se actualizan cada 30 s** (`accounting.messaging.metrics-refresh-fixed-delay`, en milisegundos). Consultan la base en ese job, no en cada scrape. Si la base falla, quedan los últimos valores y sale un `WARN`.
- **La antigüedad se calcula en MySQL** (`TIMESTAMPDIFF` contra `UTC_TIMESTAMP()`), en una sola consulta y sin traer la fila. `created_datetime` lo pone MySQL en UTC, y como Java lo lee como `Instant` (#304), no depende de la zona de la JVM.
- **`inbound` no incluye `courses.events` ni `administration.events`.** Tienen su propio listener. Sus duplicados sí se cuentan, porque pasan por `registerIfAbsent`, y su DLT también.
- **`failed` se cuenta en cada intento.** Un fallo técnico que agota los 3 intentos suma 3 en `failed` y 1 en `dlt`.
- **Un duplicado se cuenta en el momento**, aunque después la transacción se revierta.
- **El lag de publicación es lo que espera un evento antes de salir**, y en un flujo encadenado se suma por cada salto: una compra de Mercado son tres (`HOLD_CREATED`, `ITEM_CREDITED`, `HOLD_CONFIRMED` + `BALANCE_DEBITED`). Incluye la espera de la próxima corrida del relay y la confirmación del broker. Solo se registra para las filas que salieron y quedaron marcadas. Los límites del histograma (de 0,1 s a 60 s) rodean la cadencia del relay (1 s) y la de antes (5 s), y los umbrales del panel (2 s y 5 s) son por salto, no por compra. Los gauges de arriba no ven esta espera, porque se refrescan cada 30 s y una fila sale mucho antes.
- **El lag va de un reloj a otro.** Empieza en `created_datetime`, que pone MySQL, y termina en el `published_at` que guarda `OutboxRelay` al marcar la fila, que sale del reloj de la JVM. Los dos son instantes (#304), así que la zona de la JVM no corre nada; antes, en una máquina en -03, cada fila daba 3 horas de espera. Lo que sí se suma es un desfase entre los relojes de la base y de la JVM, y un valor negativo Micrometer lo descarta.

Consultas de Prometheus para los paneles:

| Panel | Consulta |
|---|---|
| Outbox pendiente | `accounting_messaging_outbox_pending` |
| Antigüedad del outbox | `accounting_messaging_outbox_oldest_pending_age_seconds` |
| Publicaciones del relay | `sum by (result) (rate(accounting_messaging_outbox_publish_total[5m]))` |
| Espera del outbox hasta publicar | `histogram_quantile(0.95, sum by (le) (rate(accounting_messaging_outbox_publish_lag_seconds_bucket[5m])))` (y `0.5` para la mediana) |
| Mensajes de entrada | `sum by (topic, result) (rate(accounting_messaging_inbound_total[5m]))` |
| Duplicados | `sum by (event_type) (increase(accounting_messaging_inbound_duplicate_total[1h]))` |
| Mensajes al DLT | `sum by (topic, reason) (increase(accounting_messaging_dlt_total[1h]))` |

**Para alertar:** si `accounting_messaging_outbox_oldest_pending_age_seconds` supera unos minutos, el relay está trabado. Si `accounting_messaging_dlt_total` aumenta, hay un mensaje para mirar en el DLT.

---

## 12. Traza por Kafka (sprint 2, A1.1)

El relay publica más tarde y en otro hilo, así que sin esto la traza del pedido que originó un
evento se perdía en el outbox, y del lado del consumo ninguna línea de log tenía traza.
El `contratos-kafka` del `develop` de Tema 11 permite el header `traceparent` como texto W3C
(tpi-notifications#56). La v5 del Skill Hub todavía no lo menciona. Lo que prohíbe son los JAR
compartidos entre equipos, los serializadores propietarios y las clases Java en los headers, y un
`traceparent` en texto plano no es ninguna de esas cosas, así que no lo contradice. Falta que T11
publique la versión nueva.

**Cómo viaja:**

1. **Al escribir en el outbox:** `OutboxEventWriter` guarda en la columna `traceparent` la traza
   vigente (la del pedido HTTP, o la del mensaje de Kafka que se está procesando). Si no hay una
   traza W3C válida, queda `NULL`: un header basura nunca rompe la transacción de negocio.
2. **En el relay:** `OutboxRelay` abre la traza de cada fila mientras la publica, así su línea
   "Evento ... publicado en ..." la lleva, y `KafkaEventPublisher` la manda como header
   `traceparent`. Una fila sin traza sale sin header.
3. **Al consumir:** `KafkaTraceRecordInterceptor` (lo instala `KafkaMessagingConfig` en todos los
   contenedores) pone la traza del header en el MDC antes del listener y la saca al terminar.
   Cubre el despacho común y los listeners de `courses.events` y `administration.events` sin
   tocarlos. Cada reintento la vuelve a abrir.
4. **Encadenado:** si un handler escribe una respuesta en el outbox, la respuesta sale con la
   misma traza que trajo el comando.
5. **DLT:** el mensaje conserva su header (`DeadLetterPublishingRecoverer` copia los headers), y
   `DeadLetterMetricsRecoverer` deja un WARN con la traza. Spring Kafka (4.0.0) llama al
   manejador de errores, y con él al recoverer, antes de `afterRecord`: la traza que abrió el
   interceptor sigue en el MDC, así que el recoverer no hace nada propio. Si una versión de Spring
   cambiara ese orden, `KafkaDeadLetterTest` lo detecta.

**Reenvío de una respuesta** (`OutboxEventPort.resend`, comando repetido):

| Estado de la fila | Traza con la que sale |
|---|---|
| Ya publicada | La de la entrega repetida que provocó el reenvío. Si no trae, conserva la original |
| Todavía pendiente | La original: esa publicación la sigue causando el primer pedido |
| Purgada | La de la entrega repetida (se reinserta) |

Es la práctica de W3C y OpenTelemetry: un envío lleva la traza de la operación que lo causa. La
original no se pierde: queda en `outbox_events_audit` y el `eventId` es el mismo.

**Para tu código:**
- No hace falta hacer nada para tener la traza: si tu handler corre en el hilo del listener, sus
  logs ya la llevan, y lo que escriba en el outbox también.
- No abras hilos propios ni uses `@Async` dentro de un handler: el MDC no viaja a otro hilo.
- Si necesitás la traza vigente, usá `TraceContext.current()`; para poner una, `TraceContext.open`
  con try-with-resources. Nunca `MDC.put("traceparent", ...)` a mano.

**Con el tracer (S2, #104):**
- `TraceContext` sigue siendo el punto de entrada, y por dentro pasa por el tracer
  (`TracePropagation`): la traza que abre queda como contexto vigente del tracer. El outbox y el
  interceptor de consumo no cambiaron. Detalle en `docs/observability/tracing.md`.
- `TraceContext.current()` también ve los spans que el tracer abre solo. Una fila escrita en un
  pedido HTTP guarda el span de Accounting (hijo del del Gateway), y una escrita en un job guarda
  la traza de esa corrida.
- El relay usa `TraceContext.openOnly`: una fila sin traza se publica sin header, no con la traza
  de la corrida del relay.
- En el consumo, Accounting sigue la traza del header tal como llegó: no crea un span propio, así
  que el `spanId` de los logs es el del que mandó el mensaje. Para un span propio está
  `TracePropagation.open(traceparent, nombre)`, que devuelve un alcance para cerrar en
  `afterRecord`; todavía no se usa.
- El filtro HTTP ya no lee el `traceparent` (lo hace Spring) y el interceptor del Gateway lo toma
  del tracer.
- `X-Request-Id` no viaja por Kafka: en el consumo, `requestId` sale con `-`.

**Logs nuevos:**

| Dónde | Nivel | Qué dice |
|---|---|---|
| `OutboxRelay` | `INFO` | `Evento <eventId> de tipo <eventType> publicado en <tópico>` |
| `InboundEventDispatcher` | `INFO` | `Handled <eventType> <eventId> from <tópico>` (lo ignorado sigue en `DEBUG`) |
| `DeadLetterMetricsRecoverer` | `WARN` | `Mensaje de <tópico> (particion, offset) enviado al DLT: <motivo>` |
| `accounting.audit` | `INFO AUDIT` | `EVENT_SENT_TO_DLT`, actor `SYSTEM`, con el `eventId`, el `eventType`, el `producer` declarado y el motivo (ver `docs/observability/audit.md`) |

---

## 13. Entorno fuera del compose (sprint 2, A1.3)

Qué necesita el micro para correr fuera de `.compose` (la plataforma de `tpi-system-compose`, en
local o en la mesh, o un MySQL administrado). Se levanta con la skill `levantar-micro` o
`/preparar-plataforma`, que usan `.tpi/platform/`.

**Template.** `.tpi/platform/` es la copia del template de equipos de `tpi-system-compose`
(`team/`), y `VERSION` guarda el commit de `main` del que salió. `verify.sh` avisa "template is
behind main" cuando la plataforma lo actualiza. La única diferencia con el original es nuestra:
la línea `KAFKA_CONSUMERS_ENABLED` de `docker-compose.yml`. Al actualizar el template, hay que
conservarla.

**Perfil.**
- **El archivo base no fija perfil (#252):** el perfil lo elige siempre quien levanta el
  servicio. Sin perfil la app no arranca, porque el datasource lo declara cada perfil; el error
  de arranque de Spring Boot ("Failed to configure a DataSource") lo dice: "no profiles are
  currently active". Así, un despliegue que olvidó la variable
  falla en vez de levantarse en `dev` en silencio, con Swagger prendido y los consumers apagados.
  En local: `./mvnw spring-boot:run -Dspring-boot.run.profiles=dev`, o
  `SPRING_PROFILES_ACTIVE=dev` en la configuración de ejecución del IDE.
- El template pasa `SPRING_PROFILES_ACTIVE=prod` por defecto, como el resto de la plataforma, y
  `SPRING_DATASOURCE_*`, que es lo que lee `application-prod.properties`.
- **La mesh corre en `prod`:** ni `.env.example` ni `preparar.sh` fijan el perfil, así que rige el
  default del template (verificado en el contenedor del 2026-10-12). En `prod` las consultas de
  cuentas, el historial de vidas y el inventario (`equip-summary`) están prendidos. Las
  consultas requieren un `APP_CLIENT_SECRET` válido o fallan cerrado con 503
  `CLIENT_NOT_CONFIGURED`. Para probar en la mesh con `dev` hay que poner
  `SPRING_PROFILES_ACTIVE=dev` en su `.env`; ahí las consultas de cuentas quedan apagadas salvo
  `DEV_COURSE_AUTHORIZATION=true` en su `app.env` (la plantilla reenvía esa variable). La
  variable conserva su nombre histórico pero solo controla `app.accounts.queries-enabled`.

**Variables:**

| Variable | Sin ella, la app usa | En la plataforma | Para qué |
|---|---|---|---|
| `KAFKA_SERVERS` (o `KAFKA_BOOTSTRAP_SERVERS`) | `localhost:9094`; con el perfil `prod`, no arranca (#252) | La pone `up.sh`: `event-bus:29092` en local y `tpi-plataforma.tail767776.ts.net:9092` en la mesh | Broker. La primera la inyecta `tpi-system-compose`; la segunda es la que documenta T11 |
| `KAFKA_CONSUMERS_ENABLED` | `false`; con el perfil `prod`, `true` (#252) | `true` (template) | Listener común de `accounting.events`, `market.events` y `challenges.events`. En el repo va apagado para que nadie consuma del bus compartido desde su máquina |
| `COURSES_EVENTS_TOPIC`, `ADMINISTRATION_EVENTS_TOPIC` | `courses.events`, `administration.events` | No se tocan | Solo por si un entorno usa otro nombre |
| `APP_CLIENT_SECRET` | Vacío | Vault (`--vault`) o `.env` | Token de servicio: PAR-12 de Cursos por cohorte y demás llamadas como servicio (sección 9). Vacío, esas llamadas fallan y no se abre ninguna cuenta |
| `BACKOFFICE_PAR12_BOOTSTRAP_ENABLED` | `false` | — | Apagado desde el 2026-10-20 (PAR-12 sale de Cursos por cohorte). El GET de PAR-12 a Backoffice al arrancar. Si falla, el arranque sigue con el valor local: el último guardado en `life_parameters` o, si la tabla está vacía, el default 3/3 |
| `OTEL_EXPORTER_OTLP_ENDPOINT` | Vacía: no se exportan spans | Vacía (la plataforma no tiene colector) | Si se define, los spans del tracer (S2, #104) se exportan por OTLP a ese endpoint (`TracingExportConfig`). La traza en los logs (`traceId`, `spanId`) funciona igual sin ella |
| `SPRING_PROFILES_ACTIVE` | Ninguno: no arranca (#252) | `prod` (template) | Ver "Perfil" |
| `SPRING_DATASOURCE_URL`, `_USERNAME`, `_PASSWORD` | — | Las arma el template desde `DB_URL`, `SEGMENT` y `DB_PASSWORD` | Solo las lee `prod`. `dev` lee `DB_URL`, `DB_USER` y `DB_PASSWORD` |

**Tópicos.** Los crea Tema 11; nosotros nunca: `accounting.events`, `courses.events`,
`challenges.events`, `market.events` y `administration.events`, cada uno con su `.DLT`. La
fuente es `event-bus/init-topics.sh` de `tpi-notifications`; el de `tpi-system-compose` es una
copia.
- `KafkaTopicCheck` solo verifica `accounting.events` y `accounting.events.DLT`, los que
  Accounting publica. Si falta alguno, el relay no publica y queda un log `ERROR` que lo nombra.
- Los tópicos de entrada no se verifican: si falta uno, ese consumidor no recibe mensajes y
  Accounting no avisa. Lo único que queda es el `WARN` repetido del cliente de Kafka con
  `UNKNOWN_TOPIC_OR_PARTITION`.
- El listener común solo se suscribe a los tópicos que tienen algún handler activo: un dominio
  apagado por flag no consume nada. Los comandos de holds están prendidos
  (`app.holds.commands.enabled=true`) para la compra directa. La carrera entre `createHold`
  y la baja de cuenta está resuelta (PR #251; ver `CLAUDE.md`, Pendientes,
  "Liberación de holds de monedas por baja de cuenta").

**Una sola instancia.** Cada instancia de la mesh tiene su propia base, así que no puede haber
dos `accounting-service` registrados a la vez (`/preparar-plataforma` lo chequea). Si algún día
dos instancias comparten la base, `OutboxRelayLock` evita que dos relays publiquen juntos.

**MySQL administrado.** Los triggers de auditoría necesitan que el usuario de la app tenga
`SUPER` o que el servidor tenga `log_bin_trust_function_creators=1` (`CLAUDE.md`, "Comandos").
Hace falta para `V10` y para toda migración que recree un trigger, por ejemplo la de la traza por
Kafka (`V20261004172124`, de la #106). Sin eso, Flyway falla y el servicio no arranca.

**A confirmar: `prod` con `--vault`.** El overlay de Vault resetea `DB_PASSWORD` para que mande
el archivo del Agent, pero no `SPRING_DATASOURCE_PASSWORD`, que Compose ya armó con el
`DB_PASSWORD` del `.env`. Con `prod`, entonces, la contraseña de la base sale del `.env` y no
del Vault. Funciona porque `preparar.sh env` la escribe en el `.env`. Si faltara en el `.env`, el
contenedor de la base ni arranca, porque `db/mysql.yml` la exige con `:?`. El riesgo real es que
el valor del `.env` no coincida con el del Vault. Es del template de la plataforma y lo
planteamos en `tpi-system-compose#96`.
