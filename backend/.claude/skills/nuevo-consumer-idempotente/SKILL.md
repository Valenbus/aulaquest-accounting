---
name: nuevo-consumer-idempotente
description: Escribe un listener de Kafka en Accounting con idempotencia por registerIfAbsent, una sentencia nativa ON DUPLICATE KEY UPDATE sobre processed_events (PK event_id) que devuelve 1 si insertó y 0 si ya existía. Aplica el flujo de eventos (si es duplicado, se descarta) o el de comandos (si es duplicado, se republica el result_payload), confirma el offset recién después del commit, ignora los eventType que no atiende y manda al Dead Letter Topic los que atiende pero llegan mal formados. No usar para publicar mensajes (para eso está nuevo-evento-kafka).
---

# nuevo-consumer-idempotente

## Jerarquía de reglas

- Manda el `CLAUDE.md` del proyecto (sección "Mensajería"). Si algo de este skill choca con él, gana el `CLAUDE.md`.
- Los detalles salen del modelo de Accounting (grep por `processed_events`, `registerIfAbsent` o el `eventType`). El archivo no se lee entero. El `CLAUDE.md` lo ubica en `tpi-accounting/docs/accounting-modelo.md`; confirmar dónde está realmente, porque figura en sus pendientes.
- Si el modelo contradice al `CLAUDE.md`, se sigue el `CLAUDE.md` y se le avisa la diferencia al usuario.
- Si el tema está en "Pendientes" del `CLAUDE.md`, o la regla no está clara, preguntar.

## Antes de escribir código

1. Correr `no-pisar-trabajo`.
2. Explorar y proponer un plan. No escribir código hasta que el plan esté aprobado.
3. Si el consumer mueve monedas o vidas, el asiento se escribe con `nuevo-asiento-ledger`. Si responde con un mensaje, se publica con `nuevo-evento-kafka`.
4. **No escribas un `@KafkaListener` si el tópico es compartido** (`accounting.events`, `market.events`, `challenges.events`; `courses.events` y `administration.events` ya tienen su listener propio): dos listeners del mismo grupo se reparten las particiones y cada uno pierde eventos. Implementá `InboundEventHandler` (`topic()`, `eventTypes()`, `handle(InboundEvent)`) como `@Component`, con el mismo `@ConditionalOnProperty` que tu dominio. `InboundEventDispatcher` te entrega solo tus `eventType`, con el sobre ya validado (`eventId` UUID, `eventVersion` entero 1, `producer`, `payload` objeto). Si el payload no se puede leer, lanzá `MalformedInboundEventException`: va directo al DLT. Ejemplos: los adaptadores del paquete `listeners`.
5. La idempotencia (`registerIfAbsent`) y la transacción siguen siendo tuyas, dentro de `handle`: el despacho no registra nada.

## Paso 1: comando o evento

Se decide por el `event_type`, no por el tópico: con `contratos-kafka` v8 todo viaja en tópicos `<dominio>.events`.
- **Evento**: un hecho que ya ocurrió. Ejemplo: `STUDENT_ENROLLED` o `STUDENT_UNENROLLED` de Cursos. Accounting no matricula: abre y cierra la cuenta según lo que avisa Cursos (no existe `POST /accounts`).
- **Comando** (`*_REQUESTED`): un pedido que puede aceptarse o rechazarse, y quien lo manda espera la respuesta. Llega por `accounting.events`, el tópico de Accounting. Ejemplo: `HOLD_CREATE_REQUESTED` de Mercado.

Si no está claro cuál es, preguntar.

**[TODO: Confirmar contrato con el equipo de Cursos]** antes de programar consumers de `STUDENT_ENROLLED`, `STUDENT_UNENROLLED` o `COURSE_COHORT_ARCHIVED`. En el modelo actual esos contratos son provisorios y el payload puede cambiar:
- el productor es ficticio (`tema-XX-cursos-matricula`);
- los IDs vienen numéricos (`student_id: 452`, `course_cohort_id: 125`, `enrollment_id: 987`) y no como UUID, mientras que las columnas de Accounting son `CHAR(36)`;
- el curso llega como `courseCohortId`, no como `courseId`.

## Paso 2: validar el eventType

`eventType` llega como `String` y se mapea al `enum` de ese tópico. El filtro va **antes** de la idempotencia:
- Un `eventType` que Accounting no atiende (de otro equipo, o uno propio que vuelve por `accounting.events`) se ignora y se confirma, sin `registerIfAbsent` ni DLT.
- Uno que sí atiende pero llega mal formado va al Dead Letter Topic: JSON inválido, `event_id` ausente o no UUID, `event_version` ausente, como texto, decimal o distinto de 1, o payload incompleto. El sobre y el payload se leen solo en snake_case, sin alias: un mensaje en camelCase (`eventId`, `studentId`) es un mensaje mal formado.

## Paso 3: idempotencia con `registerIfAbsent`

La tabla de registro de idempotencia es `processed_events`, compartida por todo el servicio y sin FK hacia otras tablas.
- **La PK es directamente `event_id CHAR(36)`** (el `event_id` del envoltorio). La tabla **no tiene ninguna columna `id`** autoincremental. No agregarla.
- Columnas del modelo: `event_id`, `event_type`, `source_service`, `processed_at` (reloj de la base al insertar), `result_payload` (JSON, solo para comandos que exigen respuesta) y los campos de auditoría `created_user`, `created_datetime`, `last_updated_user`, `last_updated_datetime` e `is_active`.

`registerIfAbsent` es una sentencia **nativa** con `ON DUPLICATE KEY UPDATE` que devuelve 1 si insertó y 0 si ya existía. El `INSERT` lista **todas** las columnas `NOT NULL`, porque `created_user`, `last_updated_user` e `is_active` no tienen valor por defecto y sin ellas la sentencia falla en tiempo de ejecución:
```java
@Modifying
@Query(value = """
    INSERT INTO processed_events (
        event_id, event_type, source_service, processed_at,
        created_user, created_datetime,
        last_updated_user, last_updated_datetime,
        is_active
    )
    VALUES (
        :eventId, :eventType, :sourceService, NOW(6),
        :actorUser, NOW(6),
        :actorUser, NOW(6),
        TRUE
    )
    ON DUPLICATE KEY UPDATE event_id = event_id
    """, nativeQuery = true)
int registerIfAbsent(@Param("eventId") String eventId,
                     @Param("eventType") String eventType,
                     @Param("sourceService") String sourceService,
                     @Param("actorUser") String actorUser);
```
- El modelo define la firma con tres parámetros. Como `created_user` y `last_updated_user` son `NOT NULL`, hace falta un cuarto (`actorUser`) o un valor fijo en la query.
- `actorUser` es `CHAR(36)`. Qué valor se guarda cuando actúa el sistema (un consumer, sin persona detrás) está **pendiente** en el `CLAUDE.md`: preguntar.
- Las fechas se cargan explícitamente con `NOW(6)`, sin depender de los defaults. El modelo escribe `DEFAULT CURRENT_DATETIME(6)` en `last_updated_datetime`, que no es sintaxis válida de MySQL.

### Ojo con el driver JDBC

En MySQL Connector/J, `useAffectedRows` vale `false` por defecto. Con ese valor, el driver pide al servidor filas "encontradas" en vez de "afectadas", y un `ON DUPLICATE KEY UPDATE` que no cambia nada devuelve 1 en lugar de 0. Así `registerIfAbsent` nunca devolvería 0 y la idempotencia quedaría rota en silencio.

Para que se cumpla la regla del `CLAUDE.md` (1 si insertó, 0 si ya existía), la URL JDBC necesita `useAffectedRows=true`. Ese flag cambia los conteos de todos los DML de la conexión, así que se propone en el plan, se confirma con el usuario y se verifica con un test contra MySQL real.

### Consumer de eventos
```java
if (processedEvents.registerIfAbsent(eventId, eventType, producer, actorUser) == 0) {
    return; // ya procesado: se descarta y sigue
}
// aplicar el efecto de negocio
```

### Consumer de comandos
- Si devuelve 0: se recupera el `result_payload` guardado y se republica con el mismo `eventId` (`OutboxEventPort.resend`). Nunca se vuelve a ejecutar la lógica de negocio.
- Si devuelve 1: se procesa, se guarda el resultado en `result_payload` y se publica por outbox. Los rechazos también son un resultado (por ejemplo `HOLD_REJECTED` con `reason`).
- **No lo armes a mano: usá `CommandReplyProcessor`** (`services/messaging`). Hace las dos transacciones (intento y rechazo), guarda la respuesta como `StoredCommandReply` y la reenvía ante una reentrega. Vos implementás `ReplyingCommand`: `apply()` hace el cambio y devuelve la respuesta; un rechazo de negocio se lanza como subclase de `CommandRejectedException` y `rejectionReply` arma su respuesta. No lo llames dentro de una transacción: falla de entrada. Ejemplos: `HoldCommandProcessor` (con rechazos) e `ItemEquipRequestedHandlerImpl` (sin rechazos). Detalle en `docs/app_doc/persona-8-handoff.md` (secciones 1 y 10).

### Offset de Kafka

El consumer confirma el offset recién **después** de que su transacción local, incluida la fila de `processed_events`, hizo commit. Nunca antes. Si la transacción falla, el mensaje se vuelve a entregar y la idempotencia lo resuelve.

## Prohibido (`CLAUDE.md`)

- `save()` de Spring Data: pisa el registro sin avisar.
- Consultar antes de insertar: deja una carrera entre hilos.
- `INSERT IGNORE`.
- Usar la excepción de clave duplicada como mecanismo para detectar el duplicado.

## Otras reglas

- **El curso sale del payload real.** El nombre del campo depende del evento: los de matriculación de Cursos traen `courseCohortId`, y otros traen `courseId`. Leer la estructura real del JSON de ese evento en el modelo y no asumir `courseId`. En la base, la columna de la cuenta es `course_cohort_id`.
- El alcance no es un filtro ciego: algunos eventos no son de un alumno puntual. Por ejemplo, `COURSE_COHORT_ARCHIVED` da de baja todas las cuentas del curso, con el lock tomado por cuenta y no global.
- Accounting no calcula valores: usa los que vienen resueltos en el payload y los valida.
- Cada línea de log incluye `traceId`, `spanId` y `requestId`.

## Tests obligatorios

- El mismo mensaje dos veces produce el efecto de negocio una sola vez.
- `registerIfAbsent` devuelve 1 la primera vez y 0 la segunda. El test va contra la base, no contra un mock.
- Un comando duplicado republica el mismo `result_payload` sin volver a ejecutar la lógica.
- Un `eventType` desconocido termina en el DLT.
- Si la transacción local falla, el offset no se confirma y el mensaje se vuelve a entregar.

Los tests del repo usan H2, y `ON DUPLICATE KEY UPDATE` es sintaxis MySQL. Además, el conteo de 1 o 0 depende del driver de MySQL. Para el test de `registerIfAbsent` hace falta MySQL real (por ejemplo con Testcontainers), no H2. Preguntar antes de agregar la dependencia.

Correr los tests con `./mvnw verify`, con el wrapper y parado en `tpi-accounting/` (sección "Comandos" del `CLAUDE.md`). La tarea termina con los tests pasando.

## Al terminar

Explicar en lenguaje simple qué mensaje se consume, si es evento o comando y qué pasa si llega repetido.
