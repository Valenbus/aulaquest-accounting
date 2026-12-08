# Relevamiento de seguridad y trazabilidad (B0.2)

Foto de `develop` en `637cb4e` (2026-10-01): todo lo que dice este documento se verificó contra ese commit. Es la línea de base de las tareas S1 a S5 del sprint 2: logs, tracing, auditoría, seguridad de capa 1 y métricas. No cambia código: cada hallazgo dice qué tarea lo resuelve y de quién es.

**Después de la foto:** `develop` siguió avanzando (el 2026-10-02 está en `b5967d6`) y el documento no se actualiza con cada merge. Lo que entró después y toca este relevamiento: el cliente del Gateway (`services/gateway`, PR #70) y el reenvío de respuestas del outbox (PR #69), que le agrega a `OutboxEventWriter` un logger con tres `log.info` en español. S1 los tiene que sumar al inventario de la sección 1.

**Actualización 2026-10-09:** `GatewayCourseAuthorizationAdapter` reemplazó al adaptador de dev y consulta Cursos por el Gateway cuando `app.accounts.queries-enabled=true`. La validación de participantes y docentes usa membership; Cursos ya admite `MS` con `course.enrollment.read` en la ruta de cohorte ([PR #94](https://github.com/2026-P4-BE/tpi-course/pull/94)). Las consultas están habilitadas en producción; queda pendiente la prueba de punta a punta en la mesh, que corre con el perfil `prod` (ver la actualización del 2026-10-20 más abajo). Las referencias al adaptador de dev más abajo describen únicamente la foto original.

Marcas: 🔴 hay que corregir · 🟡 revisar · 🟢 está bien.

**Perfil que corre en la plataforma:** la plantilla de compose inyecta `SPRING_PROFILES_ACTIVE=prod` por defecto; cuando se hizo este relevamiento, la `.env` de la mesh lo cambiaba a `dev`, y la foto de `dev` describe esa mesh. **Actualización 2026-10-20:** la mesh corre en `prod` desde antes de #252: ya era así el 2026-10-10, cuando `37bc705d` prendió las consultas de inventario en `prod` porque la plataforma no las veía. La copia fijada en `.tpi/platform` no fija el perfil en `.env.example` ni en `preparar.sh`, y su `docker-compose.yml` cae en `prod` por defecto; la plantilla actual de `tpi-system-compose` lo fija en `prod` en `team/.env.example`. Lo que agrega #252 es que el archivo base ya no fija `dev`: sin perfil el servicio no arranca, en vez de levantar en `dev` sin avisar.

Criterio de dato sensible (acordado para este relevamiento): **no** se loguean tokens, headers completos, payloads completos ni datos personales (nombre, mail). Los identificadores técnicos (`studentId`, `accountId`, `eventId`, `holdId`) y los montos **sí** se pueden loguear: sin ellos no se puede diagnosticar nada.

## 1. Logs

### Configuración actual

| Dónde | Qué hay |
|---|---|
| `application.properties` | `logging.level.root=WARN`, `logging.level.accounting.audit=INFO`, patrón `logging.pattern.correlation=[%X{traceparent:--} %X{requestId:--}]` |
| `application-dev.properties` | `spring.jpa.show-sql=true` en la foto. **Actualización 2026-10-04 (S1, `ad07fd55`):** pasó a `false`; el SQL sale por el logger, con nivel y traza |
| `application-prod.properties` | `spring.jpa.show-sql=false` |
| `src/test/resources` | `show-sql=true` y `logback-test.xml` con `org.hibernate.orm.jdbc.bind` en `TRACE`: imprime el valor de cada parámetro SQL en los tests |
| Backend | Logback (el default de Spring Boot). S1 lo cambia por Log4j2 y `logback-test.xml` deja de aplicar |

Con `root=WARN`, los `INFO` y `DEBUG` de nuestras clases **no salen** en ningún perfil. Solo sale `accounting.audit`, que tiene su propio nivel.

### Inventario

31 clases con logger, unas 57 llamadas escritas a mano: 10 `DEBUG`, 18 `INFO`, 14 `WARN` y 15 `ERROR`. No hay `System.out`, `System.err` ni `printStackTrace` en `src/main`. Nuestro código no loguea tokens, headers ni payloads completos.

### Hallazgos

| | Hallazgo | Dónde | Lo resuelve |
|---|---|---|---|
| 🟢 | **Resuelto el 2026-10-05** (el 500 deja su línea `ERROR` con la excepción y responde siempre el mismo mensaje). Era: un error no previsto (500) no deja ninguna línea de log y devuelve `exception.getMessage()` al cliente, que puede traer detalle interno (SQL, nombres de clases) | `GlobalExceptionHandler.handleUnexpectedException` | S4 (respuestas uniformes) |
| 🔴 | Con `root=WARN`, los `INFO` de hechos de negocio (matrícula procesada, PAR-12 aplicado, corridas de jobs) nunca se ven | `application.properties` | S1 (niveles por paquete) |
| 🟡 | Valores que vienen de afuera se loguean sin sanear: `eventType` y `paramKey` de Kafka, `traceparent` y `X-Request-Id` en el MDC, el `reason` libre de la reversión. Un salto de línea en esos valores permite falsear líneas de log | `AdministrationEventsListener`, `CoursesEventsListener`, `InboundEventDispatcher`, `TraceCorrelationFilter`, `LedgerReversalServiceImpl` | S1 (`%enc{...}{CRLF}` en el patrón) |
| 🟡 | Un duplicado esperable se loguea como `INFO` ("PAR-12 event already processed"). Por la regla del sprint es `DEBUG` | `AdministrationEventsListener` | Meli |
| 🟡 | Log y después `throw` de la misma falla: queda la línea propia y la del manejador de Kafka o de Spring. Para los `CRITICAL` está bien (es la señal), pero conviene que la segunda no repita el stack | `MysqlConnectionGuard`, `HoldTransactionServiceImpl`, `LifeHoldTransactionServiceImpl`, `LifeHoldDeactivationAdapter`, `ReservedLives` | S1 |
| 🟡 | Mensajes en dos idiomas y dos prefijos (`CRITICAL` y `CRITICO`). La regla ya existe (`.ai/rules/clean-code.md` pide logs en inglés) y hoy no se cumple: hay logs en español en mensajería y también afuera (`MysqlConnectionGuard`, `ChallengeAbortFlow`) | mensajería y casos sueltos en otros paquetes | S1 (unifica el prefijo; cada dueño traduce los suyos) |
| 🟡 | `TRACE` de los parámetros SQL en tests: no llega a producción, pero mete valores reales en cada log de CI | `logback-test.xml` | S1 |
| 🟢 | **Resuelto el 2026-10-04** (S1, `ad07fd55`: `show-sql=false` en `dev`; ya lo estaba en `prod`, que es el perfil de la plataforma). Era: `spring.jpa.show-sql=true` en `dev`, que en la foto era el perfil de la plataforma: cada SQL salía por stdout, sin nivel y sin traza | `application-dev.properties` | S1 |
| 🟢 | En la foto original, el adaptador de dev de Cursos avisaba con `WARN` cada vez que concedía sin preguntar; el adaptador real lo reemplazó | `DevCourseAuthorizationAdapter` (retirado) | — |

### Contextos sin traza

El MDC tiene dos claves, `traceparent` y `requestId`, y se llena en dos lugares:

- **HTTP:** `TraceCorrelationFilter` copia `traceparent` y `X-Request-Id` tal como llegan. Guarda el `traceparent` crudo, no `traceId`/`spanId`, y si el Gateway no manda `X-Request-Id` no genera uno.
- **Dos jobs:** `CoinsReconciliationJob` y `LivesReconciliationJob` ponen un `requestId` propio por corrida (`<nombre-del-job>-<UUID>`) y lo sacan al terminar. No tienen `traceparent`. (`LifeHoldExpirationScheduler` hacía lo mismo hasta que la #97 lo eliminó.)

S2 parte de esa convención de los jobs, que ya existe: la reusa o la reemplaza por el span, pero no arranca de cero.

Quedan sin ningún dato de correlación:

- **Kafka:** `InboundEventsListener` (despacho común), `CoursesEventsListener`, `AdministrationEventsListener`, y el relay al publicar (`OutboxRelay`). Lo resuelve Aylen con el tracer de S2.
- **Los otros cuatro jobs:** `OutboxRelay`, `OutboxCleanupJob`, `OutboxBacklogMetricsJob` y `KafkaTopicCheck` (corre cada 60 s hasta encontrar todos los tópicos y loguea `CRITICO` si falta alguno). Lo resuelve S2 (un span por corrida).

Los `@Scheduled` del servicio son seis: `KafkaTopicCheck`, `OutboxRelay`, `OutboxCleanupJob`, `OutboxBacklogMetricsJob`, `CoinsReconciliationJob` y `LivesReconciliationJob`. Los dos de conciliación van por flag y están prendidos: el de monedas desde el sprint 2 (F0.2, `app.coins.reconciliation.job-enabled=true`), todos los días a las 04:00 UTC, y el de vidas desde la HU83 (#163, `app.lives.reconciliation.job-enabled=true`), todos los días a las 04:30 UTC. En la foto original el de vidas estaba apagado. Después de la foto entró `CoinHoldExpirationScheduler` (vencimiento de holds de monedas, PR de coin holds), que también pone un `requestId` propio por corrida; no está en estos conteos.

> **Actualización 2026-11-05:** `AccountArchiveRecoveryDispatcher` reacciona a `ApplicationReadyEvent`, al `AFTER_COMMIT` de `COURSE_COHORT_ARCHIVED` y a un scheduler periódico. Al arrancar abre la traza `account-archive-recovery`; después del commit salta al executor `account-archive-`, fuera del hilo consumidor, y continúa la traza y la organización que aceptaron el evento con el span `account-archive`. El scheduler también queda observado por Spring. La descripción anterior a S2, que lo ubicaba dentro del consumo de Kafka y sin traza, ya no aplica.

## 2. Auditoría (`accounting.audit`)

> **Actualización 2026-10-05:** esta sección es la foto de antes de S3. Los cinco usos relevados, más `CoinReversalRequestHandlerImpl` y `CoinHoldQueryServiceImpl`, ya escriben con `AuditLogger`. Las tres líneas de la compra de vidas también (#128), y desde el 2026-10-07 las dos clases de vidas que quedaban de la segunda tabla (`LivesLedgerWriteServiceImpl` y `LivesReconciliationController`): ya no queda ninguna línea provisoria. El estado vigente está en `audit.md`. Las filas de vidas de la segunda tabla muestran cómo eran las líneas provisorias, no cómo son hoy: la compra sale con el `producer` de Mercado como actor, y la pérdida ya no la escribe `LivesLedgerWriteServiceImpl` con `SYSTEM`, sino la liquidación (`ChallengeAttemptSettler`) con el `producer` de Motor como actor y los detalles `eventId` y `lifeHoldId` (ver `persona-3-entrega-g.md`).

### Los usos actuales (5 relevados, más 5 de vidas desde el 2026-10-03)

| Clase | Cómo declara el logger | Qué audita | Nivel | Qué registra | Qué le falta del formato S3 |
|---|---|---|---|---|---|
| `HoldCommandProcessor` | `LoggerFactory.getLogger("accounting.audit")` | comando de hold aplicado, rechazado o reenviado; invariante roto en la confirmación | `INFO` / `ERROR` | tipo de comando, `eventId`, `holdId`, `accountId` (o `aggregateId`), `orderId`, monto, estado, motivo | actor (el `producer` no se registra), tipo de actor, `traceId`; el resultado no tiene un campo fijo |
| `LedgerReversalServiceImpl` | `@Slf4j(topic = "accounting.audit")` | reversión de monedas aplicada | `INFO` | rol y id del actor, asiento nuevo y original, `accountId`, monto, saldo, motivo | `traceId`, tipo de actor; **los rechazos no se auditan** (`CoinReversalRequestHandlerImpl` no loguea) |
| `CoinsHistoryServiceImpl` | `@Slf4j(topic = "accounting.audit")` | consulta de historial de monedas por un ADMIN | `INFO` | actor, `studentId`, `courseId`, página, filtros | `accountId`, resultado (se loguea **antes** de ejecutar), tipo de actor, `traceId` |
| `LivesHistoryServiceImpl` | `@Slf4j(topic = "accounting.audit")` | consulta de historial de vidas por un ADMIN | `INFO` | igual que monedas | igual que monedas |
| `InventoryQueryServiceImpl` | `@Slf4j(topic = "accounting.audit")` | consulta de historial de ítems por un ADMIN | `INFO` | actor, `studentId`, `courseId`, página | igual que monedas |

Desde 2026-10-03 se suman cinco líneas de vidas en cuatro clases, **provisorias hasta el helper de S3** (hoy migradas: detalle en `persona-3-entrega-g.md`, "Auditoría de la compra (migrada)" y "Auditoría de la pérdida, la conciliación y la recuperación (migrada)"). En ese momento, las tres que entraban por Kafka se escribían dentro de una transacción que todavía podía revertirse: si se revertía, la línea quedaba sin un cambio detrás (el mismo patrón que usaban entonces `HoldCommandProcessor` y `COINS_REVERSAL`). Hoy salen con `AuditLogger.record`, después del commit: si la transacción se revierte, no hay línea (ver `audit.md`).

| Clase | Cómo declara el logger | Qué audita | Nivel | Qué registra | Qué le falta del formato S3 |
|---|---|---|---|---|---|
| `LivesPurchaseServiceImpl` | `LoggerFactory.getLogger("accounting.audit")` | compra de vida aplicada (`LIFE_PURCHASE_CREDITED`), después del asiento; orden repetida que no se acredita (`LIFE_PURCHASE_DUPLICATE_ORDER`) | `INFO` | actor `SYSTEM`, `accountId`, asiento, `eventId`, `orderId`, cantidad comprada y aplicada, `livesAfter`, `maxLives` | `traceId` (entra por Kafka, sin MDC hasta S2) |
| `LifePurchaseConfirmedHandlerImpl` | `LoggerFactory.getLogger("accounting.audit")` | compra rechazada (`LIFE_PURCHASE_REJECTED`) | `INFO` | actor `SYSTEM`, `correlationId`, `orderId`, `studentId`, `courseId`, cantidad, motivo | `traceId`; `accountId` (la cuenta puede no existir) |
| `LivesLedgerWriteServiceImpl` | `LoggerFactory.getLogger("accounting.audit")` | pérdida de vida (`LIFE_CHALLENGE_DEDUCTED`), después del asiento (hoy la escribe `ChallengeAttemptSettler`, ver la nota de arriba) | `INFO` | actor `SYSTEM`, `accountId`, asiento, `challengeId`, `livesAfter` | `traceId` (entra por Kafka) |
| `LivesReconciliationController` | `LoggerFactory.getLogger("accounting.audit")` | conciliación de vidas pedida por un ADMIN (`LIVES_RECONCILIATION_REQUESTED`), con el reporte armado | `INFO` | actor `ADMIN`, `courseId`, `batchSize`, cuentas revisadas, con diferencias y no concluyentes | — |

Con `@Slf4j(topic = ...)` **cualquier** log de esas clases cae en auditoría, también uno técnico que se agregue después. El helper de S3 evita esa trampa.

Dos de los cinco usos relevados **no se ejecutan hoy**, porque su clase está apagada por flag:

- `HoldCommandProcessor`: `app.holds.commands.enabled=false`.
- `LivesHistoryServiceImpl`: `app.lives.history.enabled` no está configurada en ningún lado, y sin ella vale `false`.

> **Actualización 2026-10-07 (#120):** `app.holds.commands.enabled` pasa a `true`, así que `HoldCommandProcessor` ya se ejecuta (con `accounting.messaging.consumers-enabled=true`, prendido en la plataforma). Su auditoría ya usa `AuditLogger` desde la #118.

> **Actualización 2026-10-06 (#133):** `app.lives.history.enabled` ya está declarada, en `false` en `application.properties` y sin cambio en dev. Además, el historial se carga solo si también está en `true` `app.accounts.queries-enabled`: lo gobiernan dos flags, no uno. Sigue apagado en todos los perfiles; se prende en prod con las consultas de cuenta (G12-HU82 T02, después de G12-HU48).

> **Actualización 2026-10-10 (#194):** `app.lives.history.enabled` está prendido en `prod`, junto con las consultas de cuenta; sigue apagado en el perfil base y en dev.

### Lo que ya audita la base: tablas espejo

Además del logger, el servicio tiene auditoría por fila. Los triggers de `V10__create_audit_triggers.sql` y `V20260925120002__audit_account_configuration.sql` copian cada alta y cada cambio a la tabla `<table>_audit` de diez tablas. Ocho son de negocio: `student_accounts`, `coins_ledgers`, `lives_ledgers`, `inventory_items`, `coin_holds`, `life_holds`, `life_parameters` y `cohort_archive_jobs` (los dos ledgers solo tienen trigger de alta, porque son inmutables). Las otras dos son de mensajería: `outbox_events` (alta y cambio) y `processed_events` (solo alta). `CLAUDE.md` define la auditoría justamente como esas tablas espejo.

Por eso, todo lo que escribe una fila ya queda auditado en la base. Lo que le falta es la línea en `accounting.audit`, que dice en un solo lugar quién hizo qué y con qué resultado. Las consultas y los rechazos por HTTP no escriben ninguna fila: para ellos la línea de log es el único rastro posible. El rechazo de una reversión de monedas, que llega por Kafka, es un caso intermedio: `CoinReversalRequestHandlerImpl` registra el evento en `processed_events` antes de procesarlo, y esa alta sí tiene trigger. Pero el motivo se guarda después, al actualizar `result_payload`, y ese cambio no tiene trigger: en la tabla espejo queda que el pedido llegó, no por qué se rechazó.

### Acciones críticas sin línea en `accounting.audit`

Insumo para la lista que publica S3. Cada dueño aplica el formato en su código. Los dueños son los del reparto del sprint 2, no los autores originales del código.

| Acción | Línea en `accounting.audit` | Tabla espejo | Dueño |
|---|---|---|---|
| Rechazo de una reversión de monedas | no | `processed_events_audit` registra que el pedido llegó; el motivo del rechazo no queda | Flor |
| Consulta del estado de una cuenta por ADMIN, PROFESSOR o GESTOR (`GET /{studentId}`) | sí, `ACCOUNT_QUERY` con `AccountQueryAudit` desde 2026-10-09 | no (es una lectura) | Valentina |
| Consulta del inventario por ADMIN (`GET /{studentId}/items`) | no (sí el historial) | no (es una lectura) | Juli |
| Conciliación de monedas pedida por ADMIN | no | no (solo diagnostica) | Flor |
| Conciliación de vidas pedida por ADMIN | sí, con `AuditLogger` desde 2026-10-07; desde el 2026-10-10 (#190) la escribe el servicio (`LivesReconciliationServiceImpl.requestCohortReport`) con `AuditActor.admin`, como el resto de las acciones de ADMIN | no (solo diagnostica) | Isma |
| Alta, reactivación y baja de cuenta, y archivado de cohorte | sí, con `AuditLogger` desde 2026-10-09 (`AccountLifecycleAudit`: `ACCOUNT_CREATED`, `ACCOUNT_REACTIVATED`, `ACCOUNT_DEACTIVATED`, `ACCOUNT_ARCHIVED`, `COHORT_ARCHIVED`) | `student_accounts_audit`, `cohort_archive_jobs_audit` | Valentina |
| PAR-12 aplicado | sí; `PAR12_APPLY` en `AuditLogger` para resultados de `apply` y GET inicial válido | `life_parameters_audit` | Meli |
| Confirmación y liberación de hold de monedas | sí, en `HoldCommandProcessor` (prendido desde la #120) | `coin_holds_audit`, `student_accounts_audit`; la confirmación además `coins_ledgers_audit` | Nacho |
| Liberación de holds por orden (**no se implementa**: la cancelación libera por postor, cada liberación con la auditoría de `HOLD_RELEASE`) | — | — | Nacho |
| Pérdida de vida | sí, con `AuditLogger` desde 2026-10-07, en la liquidación (`ChallengeAttemptSettler`), con el `producer` de Motor como actor | `lives_ledgers_audit`, `life_holds_audit`, `student_accounts_audit` | Isma |
| Compra de vida, aplicada o rechazada | sí, con `AuditLogger` desde 2026-10-06, #128 (`LivesPurchaseServiceImpl`, `LifePurchaseConfirmedHandlerImpl`) | `lives_ledgers_audit`, `student_accounts_audit` (el rechazo no escribe en las tablas de negocio) | Isma |
| Consumo de ítems | no | `inventory_items_audit` | Juli |
| Mensaje enviado al DLT | no; solo el log de Spring Kafka | no | Aylen |

La liberación de holds por orden (`releaseHoldsByOrder`) **no se implementa** (actualización 2026-10-23): con Mercado se acordó que la cancelación de una subasta libera con un `HOLD_RELEASE_REQUESTED` por postor (`docs/propuestas/subastas-holds.md`, punto 6; tpi-market#261), y cada liberación deja su línea `HOLD_RELEASE`. En el código queda solo la consulta `CoinHoldRepository.findPendingIdsByOrder`, que usan los tests.

### Pendientes que afectan la auditoría

No son hallazgos del código de hoy, pero S3 los tiene que tener en cuenta:

- **Valor de `SystemActor.SYSTEM_USER_ID`:** sigue sin definirse cuál es el valor definitivo de `created_user` / `last_updated_user` cuando no hay una persona detrás (consumers de Kafka y jobs). Es un pendiente de `CLAUDE.md`. El campo "actor" del formato de S3 depende de esa decisión para todo lo que no viene de un pedido HTTP. Lo decide el equipo; lo sigue Meli.
- **`releaseHoldsByOrder`:** ya no es un pendiente (2026-10-23): no se implementa, porque la cancelación libera por postor (ver arriba).
- **Vidas (compra, orden repetida, rechazo de compra, pérdida y conciliación):** desde 2026-10-03 escriben su línea en `accounting.audit` de forma provisoria, con un logger dedicado, después de aplicar el cambio y con `accountId` y tipo de actor. Dos salvedades frente al formato de S3: las de Kafka salen sin `traceId` y se escriben dentro de una transacción que puede revertirse, y los identificadores que vienen del evento no se filtran de saltos de línea (igual que las líneas existentes). Cuando S3 publique el helper, se reemplazan esas cinco llamadas (Isma). **Actualización 2026-10-07:** ya se reemplazaron todas, y la pérdida y la recuperación salen de la liquidación (`ChallengeAttemptSettler`, que llama el orquestador) con el `producer` de Motor como actor; detalle en `persona-3-entrega-g.md`, "Auditoría de la compra (migrada)" y "Auditoría de la pérdida, la conciliación y la recuperación (migrada)".

## 3. Matriz de endpoints HTTP

> **Actualización 2026-10-06 (#133):** las dos filas del historial de vidas siguen **apagadas**, pero ya no por un flag "sin configurar": `app.lives.history.enabled` está declarada en `false`, y las dos rutas se cargan solo con ese flag y `app.accounts.queries-enabled` en `true` (ver la sección 2 y la Entrega E de Persona 3).

> **Actualización 2026-10-10 (#194):** las dos filas del historial de vidas están prendidas en `prod` junto con las consultas de cuenta; siguen apagadas en el perfil base y en dev.

Ruta base `/api/accounting` (`app.api.private-path`). La autorización tiene dos capas, las de `CLAUDE.md` y `convenciones-api-gateway.md`: la capa 1 es el rol y, cuando corresponde, el scope en `@PreAuthorize`; la capa 2 es la regla del caso de uso, que incluye la validación contra Cursos. Ranking, `life-holds` y `GET /holds/{holdId}` exigen `accounting.account.read`; la reserva de desafío exige `accounting.reservation.write`. `equip-summary` también lo exige desde el PR #350 (un `ADMIN` o un alumno pasan sin scope), como se documenta abajo.

**En la foto original**, la validación no consultaba a Cursos: `DevCourseAuthorizationAdapter` concedía `PARTICIPANT_READ` sin preguntar y devolvía 503 para `TEACHING` y `RANKING_READ`. Actualmente, `GatewayCourseAuthorizationAdapter` consulta a Cursos para los tres permisos y comprueba `status=ACTIVE` e `is_active=true` antes de autorizar ranking.

**Nombres de los roles:** las tablas usan los nombres del código, `STUDENT` y `PROFESSOR`, que son los que aparecen en `@PreAuthorize`. `CLAUDE.md` los llama `ALUMNO` y `PROFESOR`: son los mismos roles.

La columna "Estado" distingue el perfil `prod`, con el que corre la mesh (actualización del 2026-10-20), del perfil `dev`, que hoy se usa solo en local y que la mesh usaba en la foto original. Varios controllers dependen de un flag.

| Endpoint | Capa 1 (`@PreAuthorize`) | Capa 2 (caso de uso) | Estado | Quién lo llama y por qué |
|---|---|---|---|---|
| `GET /courses/{courseId}/accounts/me` | `STUDENT` | alumno = `X-User-Id`; membership consultada en Cursos | activo en `prod`; en `dev` (local) requiere `DEV_COURSE_AUTHORIZATION=true` | Front: el alumno ve su saldo, vidas e ítems |
| `GET /courses/{courseId}/accounts/{studentId}` | `ADMIN`, `PROFESSOR`, `GESTOR` | PROFESSOR/GESTOR: membership validada en Cursos; auditado | activo en `prod`; en `dev` (local) requiere `DEV_COURSE_AUTHORIZATION=true` | Front de staff: ver la cuenta de un alumno |
| `GET /courses/{courseId}/accounts` | `MS` + `accounting.account.read` | `RANKING_READ`: cohorte `ACTIVE` confirmada por Cursos con token `MS` | activo en `prod`; en `dev` (local) requiere `DEV_COURSE_AUTHORIZATION=true`; prueba en mesh pendiente | Ranking: insumo para desempatar (`totalLivesLost`) |
| `GET /courses/{courseId}/accounts/{studentId}/public-detail` | `MS` + `accounting.account.read` | `RANKING_READ`, igual que el masivo; cuenta inactiva o inexistente, `404` | activo en `prod`, con los mismos flags que el masivo | Ranking: la fila de otro alumno al abrir el detalle. Sin identificadores en el cuerpo |
| `GET /courses/{courseId}/accounts/me/coins-movements` | `STUDENT` | alumno = `X-User-Id` | activo | Front: historial propio de monedas |
| `GET /courses/{courseId}/accounts/{studentId}/coins-movements` | `ADMIN` | auditado | activo | Front de staff |
| `GET /courses/{courseId}/accounts/me/lives-movements` | `STUDENT` | alumno = `X-User-Id` | activo en prod desde el 2026-10-10 (`app.lives.history.enabled=true` con las consultas de cuenta); apagado en el perfil base y en dev | Front: historial propio de vidas |
| `GET /courses/{courseId}/accounts/{studentId}/lives-movements` | `ADMIN` | auditado | activo en prod desde el 2026-10-10 (mismos flags) | Front de staff |
| `GET /courses/{courseId}/accounts/{studentId}/lives-availability` | `MS` + `accounting.account.read`, o `ADMIN` | — (sin capa 2: no consulta a Cursos, a propósito) | activo en todos los perfiles (`app.lives.availability.enabled=true`) | Roadmap: el Gate de vidas (acta §3.1). Sin línea de auditoría: la llama el Gate en cada inicio de desafío |
| `GET /courses/{courseId}/accounts/me/items` | `STUDENT` | alumno = `X-User-Id` | activo en `prod` y en `dev`; apagado en el perfil base | Front: inventario propio |
| `PUT /courses/{courseId}/accounts/me/items/equipped` | `STUDENT` | alumno = `X-User-Id`; la selección es del propio alumno | activo en todos los perfiles (`app.inventory.equipment.enabled=true`) | Front: confirmar el equipamiento antes del desafío. Deja línea `ITEMS_EQUIPMENT_UPDATED` |
| `GET /courses/{courseId}/accounts/{studentId}/items` | `ADMIN` | — | activo en `prod` y en `dev`; apagado en el perfil base | Front de staff |
| `GET /courses/{courseId}/accounts/{studentId}/items-history` | `ADMIN` | auditado | activo en `prod` y en `dev`; apagado en el perfil base | Front de staff |
| `GET /courses/{courseId}/accounts/me/items-movements` | `STUDENT` | alumno = `X-User-Id` | activo en `prod` y en `dev`; apagado en el perfil base | Front: historial propio de movimientos de ítems (compra, cargas, revocación) |
| `GET /courses/{courseId}/accounts/{studentId}/items-movements` | `ADMIN` | auditado (`ITEMS_MOVEMENTS_QUERY`) | activo en `prod` y en `dev`; apagado en el perfil base | Front de staff |
| `GET /courses/{courseId}/accounts/{studentId}/equip-summary` | `MS` con `accounting.account.read`, `ADMIN`, `STUDENT` | STUDENT: solo si `{studentId}` = `X-User-Id` | activo en `prod` y en `dev`; apagado en el perfil base | Roadmap (pantalla de inventario) y Mercado (tope de compra de vidas, lee solo `currentLives` y `reservedLives`), según el modelo ("Endpoints para Roadmap"); el alumno, su propio resumen |
| `POST /courses/{courseId}/challenge-reservations` | `MS` + `accounting.reservation.write` | el `studentId` viaja en el body (lo manda Motor) | activo | Motor: reserva los ítems y, si hay vida en juego (`lifeAtStake`), la vida, al iniciar un desafío |
| `GET /courses/{courseId}/accounts/me/coin-holds` | `STUDENT` | alumno = `X-User-Id` | activo (`app.holds.queries.enabled=true`) | Front: holds de monedas activos del alumno (N0.3, #115) |
| `GET /courses/{courseId}/accounts/{studentId}/coin-holds` | `ADMIN` | auditado | activo (`app.holds.queries.enabled=true`) | Front de staff |
| `GET /holds/{holdId}` | `MS` + `accounting.account.read` | — (cualquier servicio con el scope lee cualquier hold) | activo (`app.holds.queries.enabled=true`) | Mercado: contingencia de holds de monedas |
| `GET /life-holds/{lifeHoldId}` | `MS` + `accounting.account.read` | — (cualquier servicio con el scope lee cualquier hold) | activo | Motor: red de contingencia si sospecha que no le llegó un evento del hold (la vía normal son los eventos) |
| `GET /courses/{courseId}/coins-reconciliation` | `ADMIN` | — | activo | Diagnóstico de monedas a pedido |
| `GET /courses/{courseId}/lives-reconciliation` | `ADMIN` | — | activo (`app.lives.reconciliation.enabled=true`; el job programado también, desde la HU83, #163) | Diagnóstico de vidas a pedido |

Los tres endpoints de `AccountController` quedan apagados por defecto también en `dev` y se habilitan con `DEV_COURSE_AUTHORIZATION=true`; los seis de inventario están activos en `dev` y, desde el 2026-10-10, también en `prod` (`app.inventory.queries.enabled=true` en `application-prod.properties`, como ya lo hacían las consultas de cuenta y el historial de vidas). En el archivo base ambos flags valen `false`.

### Endpoints del modelo que no existen en el código

Importan para la lista de endpoints `MS` de S4: hoy no hay nada que proteger, pero cuando se implementen nacen con su scope.

| Endpoint | Para quién | Dónde está definido |
|---|---|---|
| `GET .../accounts/{studentId}/coins-earned` | Roadmap | `accounting-modelo.md`, "Endpoints para Roadmap" |
| `GET .../accounts/{studentId}/lives-progress` | Roadmap | ídem |
| `GET .../accounts/progress-batch` | Roadmap | ídem |

### Rutas sin `@PreAuthorize`

| Ruta | Acceso | Comentario |
|---|---|---|
| `GET /api/accounting/public/ping` | abierta | Health check de la plataforma (`PublicHealthController`), solo `UP`/`DOWN` 🟢 |
| `/actuator/health`, `/actuator/prometheus` | abiertas | Van por el puerto de management `8091`, que no se publica 🟢 |
| Swagger (`/swagger-ui/**`, `/v3/api-docs/**`) | abiertas en `dev` y en tests | Solo se apaga en `prod`, que es el perfil de la plataforma: ahí está cerrado 🟢. En la foto la mesh corría con `dev` y estaba abierto (ver el hallazgo resuelto más abajo) |
| `/error` | abierta | La usa Spring para responder errores 🟢 |

### Hallazgos

| | Hallazgo | Lo resuelve |
|---|---|---|
| 🟡 | **Resuelto en parte el 2026-10-10.** La reserva de desafío exige `accounting.reservation.write`, y el ranking, `life-holds` y `GET /holds/{holdId}` exigen `accounting.account.read` (constantes en `ServiceScopes`; un servicio con `MS` pero sin el scope recibe 403, probado en `EndpointPermissionMatrixTest`). `GET /holds/{holdId}` lo exige desde que Mercado confirmó su token con el scope (`tpi-market#139` mergeada el 2026-10-09 y el registro de la plataforma 1.26.0, `tpi-market#126`). **Resuelto el 2026-10-21 (PR #350)** `equip-summary` también exige `accounting.account.read` a los servicios: Roadmap lo declaró en sus `needs` del registro (`tpi-roadmap#139`) y Mercado ya lo tenía. Antes de desplegar hay que confirmar que las instancias de Roadmap y Mercado en la mesh mandan el scope. Era: `hasRole('MS')` acepta a cualquier servicio y los scopes no se exigen en ningún endpoint | S4 |
| 🟢 | **Resuelto el 2026-10-05** (el filtro exige UUID y un juego coherente de headers). Era: `GatewayIdentityFilter` acepta cualquier `X-User-Id` no vacío, sin validar que sea UUID. La validación de UUID es **solo para `X-User-Id`**: `X-Service-Id` es el `sub` del servicio, que es su client id (por ejemplo `accounting-service`), no un UUID. Exigirle UUID dejaría en 401 todas las llamadas legítimas con rol `MS`. Para `X-Service-Id` alcanza con que no esté vacío | S4 |
| 🟢 | ~~El 401 sale sin cuerpo (`HttpStatusEntryPoint`) y el 403 con `ErrorApi`: no son uniformes~~ Resuelto el 2026-10-05: los dos responden `ErrorApi`, con `request_id` | S4 |
| 🟡 | El adaptador real consulta por el Gateway. Cursos ya habilitó `MS` en la ruta de cohorte y las consultas ya están encendidas en `prod`; falta la prueba de punta a punta en la mesh | Meli + Cursos |
| 🟢 | **Resuelto.** `show-sql` está en `false` en `dev` desde el 2026-10-04 (S1, `ad07fd55`) y la plataforma corre con `prod`, que apaga Swagger, al menos desde el 2026-10-10 (`37bc705d`). Desde el 2026-10-20 (#252) el archivo base no fija perfil, así que un despliegue sin `SPRING_PROFILES_ACTIVE` ya no puede caer en `dev` sin avisar: no arranca. Era: Swagger abierto y `show-sql` prendido en la plataforma, porque corre con el perfil `dev` | S4 (Swagger), S1 (`show-sql`) |
| 🟡 | `AccountController` usa `${app.api.private-path:/api/accounting}` con valor por defecto; `CLAUDE.md` pide no escribir la ruta a mano | Meli |
| 🟢 | ~~`PingController` (`GET /ping`) fuera de la ruta privada~~ Borrado el 2026-10-05 | S4 |
| 🟢 | ~~`equip-summary` no cumple el contrato con Roadmap~~ Resuelto. `EquipSummaryResponse` ya devuelve `availableBalance` y `EquipSummaryItem` suma `catalogItemId`, `itemEffect`, `applicableChallengeScope`, `maxCharges` y `remainingUses` (PR #173). Verificado contra el `develop` de Roadmap el 2026-10-10: su `clients/inventory/EquipSummary` e `InventoryItem` leen exactamente esos campos. Son los nombres Java: desde el 2026-10-11 viajan en snake_case y Roadmap lee las dos formas (su PR #178) | Juli |
| 🟡 | Cuatro endpoints del modelo no existen en el código (tabla de arriba), todos de Roadmap | A definir (Roadmap) |
| 🟢 | No hay endpoint de negocio sin `@PreAuthorize`. Desde el 2026-10-05 lo fija `EveryEndpointRequiresARoleTest`, y la columna "Capa 1" de la tabla está probada fila por fila en `EndpointPermissionMatrixTest` (401 sin identidad, 403 para quien no figura) | S4 |

**Mejora posible, no una brecha:** los `/me` de monedas, vidas e ítems no pasan por `CourseAuthorizationPort`, y `/accounts/me` sí. El adaptador real hace visible esa diferencia. Si el equipo quiere el mismo control en los cuatro, debe decidirlo Meli con los dueños de esas consultas.

## 4. Entradas por Kafka

Las mismas preguntas que para HTTP: quién puede mandar cada mensaje y qué se valida. Accounting **no** valida el `producer` (solo lo guarda en `processed_events.source_service`), así que hoy la única barrera es quién puede escribir en cada tópico, y eso lo controla Notifications.

| Tópico | `eventType` | Quién lo manda | Qué se valida | Clase |
|---|---|---|---|---|
| `accounting.events` | `HOLD_CREATE_REQUESTED`, `HOLD_INCREASE_REQUESTED`, `HOLD_CONFIRM_REQUESTED`, `HOLD_RELEASE_REQUESTED` | Mercado | sobre y payload | `HoldCommandsInboundHandler` (prendido desde la #120: `app.holds.commands.enabled=true`) |
| `accounting.events` | `COIN_LEDGER_REVERSAL_REQUESTED` | BackOffice | rol del actor **declarado en el payload** (`actorRole`) | `CoinReversalInboundHandler` |
| `accounting.events` | `ITEM_EQUIP_REQUESTED`, `ITEM_UNEQUIP_REQUESTED` | hoy sin productor; Accounting mantiene el handler | sobre y payload | `ItemEquipInboundHandler` |
| `market.events` | `ITEM_CONFIRMED` | Mercado | sobre y payload | `ItemConfirmedInboundHandler` |
| `market.events` | `LIFE_PURCHASE_CONFIRMED` | Mercado (lo emite desde su PR #78, del 2026-10-02, con producer `market-service`) | sobre y payload: `studentId`, `courseId` y `orderId` de texto, no vacíos y de 36 caracteres como máximo; `quantity` entero JSON positivo; campos desconocidos ignorados | `LifePurchaseConfirmedInboundHandler` (`app.lives.purchase.enabled=true`) |
| `challenges.events` | `CHALLENGE_COMPLETED`, `CHALLENGE_ABORTED` | Motor | sobre y campos obligatorios | `ChallengeEventsInboundHandler` |
| `courses.events` | `STUDENT_ENROLLED`, `STUDENT_UNENROLLED`, `COURSE_COHORT_ARCHIVED` | Cursos | sobre y payload | `CoursesEventsListener` |
| `administration.events` | `GLOBAL_CONFIGURATION_CHANGED` (solo `PAR-12`) | BackOffice | sobre y payload | `AdministrationEventsListener` |

**Corrección sobre el inicio de desafío:** la reserva al iniciar un intento **no es un evento**, es el endpoint REST síncrono `POST .../challenge-reservations` (Motor, scope `MS`; ver la tabla de endpoints). No hay ningún `CHALLENGE_ATTEMPT_RESERVATION_*` en el sistema: ni listener, ni handler, ni evento publicado, ni entrada en el contrato AsyncAPI. Por eso no figura en esta tabla. Lo único que Motor manda por `challenges.events` es el cierre del intento: `CHALLENGE_COMPLETED` y `CHALLENGE_ABORTED`.

| | Hallazgo | Lo resuelve |
|---|---|---|
| 🟡 | La reversión de monedas confía en el `actorRole` que trae el payload: quien pueda escribir en `accounting.events` puede pedir una reversión como ADMIN | A definir con Notifications (ACL del tópico) y Flor |
| 🟡 | Ningún handler compara el `producer` con el esperado para su `eventType` | A definir con Aylen |

## 5. Resumen por tarea

- **S1 (Log4j2):** niveles por paquete para que salgan los `INFO` propios, saneo de saltos de línea, un solo idioma y prefijo para `CRITICAL`, reemplazo de `logback-test.xml`.
- **S2 (tracing):** `traceId`/`spanId` en lugar del `traceparent` crudo, `requestId` aunque el Gateway no lo mande, span por corrida en los `@Scheduled` (`KafkaTopicCheck`, `OutboxRelay`, `OutboxCleanupJob`, `OutboxBacklogMetricsJob`, `CoinsReconciliationJob`, `LivesReconciliationJob`). Dos de ellos ya ponen un `requestId` por corrida: S2 reusa o reemplaza esa convención. Kafka, con Aylen.
- **S3 (auditoría):** helper único, migrar los 5 usos relevados (dos están apagados por flag) y las 5 líneas provisorias de vidas, auditar el resultado (no la intención) y publicar la tabla de acciones críticas de arriba. Las tablas espejo ya cubren los cambios de fila: S3 agrega la línea de log, no reemplaza los triggers. Depende de un pendiente: el valor definitivo de `SystemActor.SYSTEM_USER_ID` para el actor de los consumers y los jobs.
- **S4 (capa 1):** scopes por endpoint `MS`, UUID en `X-User-Id` (no en `X-Service-Id`, que es un client id), 401/403/500 uniformes y sin detalle interno, log del 500, test de `@PreAuthorize`, revisar `PingController` y Swagger abierto en la plataforma.
- **Otros dueños:** Cursos habilitó `MS` para la cohorte; Meli valida ranking en la mesh. Quedan niveles e idioma de los logs de cada dominio (todos), auditoría de cada dominio (todos), `producer` y DLT (Aylen), y el contrato de `equip-summary` con Roadmap (Juli).
