# Persona 3 — Entrega G: conexión real y cierre

## Alcance

Cierre del módulo de vidas de Persona 3:

- conectar los proveedores reales que ya existen;
- correr las verificaciones;
- revisar que el diff no invada otros módulos;
- documentar los contratos finales y las dependencias pendientes.

No agrega lógica de negocio nueva. El detalle de cada pieza está en las entregas A a F; acá solo va el estado final y lo que falta.

La **reversión de vidas** queda fuera: es Fase 2 (`CLAUDE.md`) y no se va a hacer en este momento (decisión del 2026-10-01). Ver "Pendientes" de la Entrega F.

## Cambios de esta entrega

| Archivo | Cambio |
|---|---|
| `src/main/resources/application.properties` | `app.lives.reconciliation.enabled=true`: prende el reporte para ADMIN, igual que en monedas. Desde la HU83 (#163) también está prendido el job programado (`job-enabled=true`, todos los días a las 04:30 UTC). |
| `test/.../lives/LivesPurchaseDispatchIntegrationTest.java` | J.89 con el `InboundEventDispatcher` real y MySQL, sin broker. Verifica que `LIFE_PURCHASE_CONFIRMED` y `ITEM_CONFIRMED` comparten `market.events` y cada uno llega solo a su handler, y que una compra mal formada no deja rastro. Parte de `AbstractDomainMySqlIntegrationTest` y crea las cuentas con `createAccount`, como pide `.ai/rules/testing.md`. Usa el PAR-12 por defecto de los tests (3/3), sin insertar en `life_parameters`. |
| `test/.../lives/LivesLedgerWriteIntegrationTest.java` | B.18: `concurrentEnrollmentsInitializeOnce`, dos altas concurrentes de la misma cuenta. |
| Auditoría de vidas | Todas las líneas de vidas en `accounting.audit` salen por `AuditLogger`: la compra, el rechazo y la orden repetida (ver "Auditoría de la compra (migrada)"), y la pérdida, la recuperación y la conciliación (ver "Auditoría de la pérdida, la conciliación y la recuperación (migrada)"). |
| `persona-3-entrega-c.md`, `persona-3-entrega-d.md` | C: B.18 pasa a cubierto. D: las referencias al contrato de Kafka pasan de v3 a v5, que tampoco define `LIFE_PURCHASE_CONFIRMED`. |
| `persona-3-entrega-b.md`, `persona-3-entrega-f.md` | Notas fechadas donde el texto ya no vale: la recuperación está implementada y `CHALLENGE_ABORTED` es una liberación de hold, no una reversión. Se actualizó el flag de conciliación. |

## Estado de cada pieza

| Pieza | Entrega | Conectada a | Flag en `application.properties` |
|---|---|---|---|
| Ledger, entidad, migraciones e inmutabilidad | B | — | — |
| Escritor (`recordCreditEntry`, `recordChallengeDeduct`) | C | Outbox real de Persona 8 | `app.lives.writer.enabled=true` |
| Inicialización (`InitialLivesPort.initialize`) | C | `AccountLifecycleServiceImpl` (Persona 1), dentro de la transacción del alta | `app.lives.writer.enabled=true` |
| Débito por desafío perdido (`recordChallengeDeduct`) | C | `LifeHoldTransactionServiceImpl` (Persona 6) | `app.lives.writer.enabled=true` |
| Recuperación (`LifeCreditService.applyRecoveryCredit`) | C/D | `ChallengeResolutionServiceImpl` (Persona 7), por `CHALLENGE_COMPLETED` con `challenge_type = LIVES` | `app.lives.writer.enabled=true` |
| Compra (`LIFE_PURCHASE_CONFIRMED`) | D | Despacho común de `market.events` (Persona 8) | `app.lives.purchase.enabled=true` |
| Historial (dos endpoints) | E | `AccountIdentityProvider` de Persona 1 | `app.lives.history.enabled=true` en prod (G12-HU82 T02), junto con las consultas de cuenta; `false` en el perfil base y en dev |
| Conciliación (reporte ADMIN) | F | `AccountAccessService` de Persona 1 | `app.lives.reconciliation.enabled=true` |
| Conciliación (job programado) | F | Igual | `app.lives.reconciliation.job-enabled=true` (HU83, #163), todos los días a las 04:30 UTC |

## Contratos que usan otras personas

| Contrato | Quién lo llama | Transacción | Qué hace Persona 3 |
|---|---|---|---|
| `InitialLivesPort.initialize(account, parameters, enrollmentReference)` | Persona 1, en el alta | La del alta: si falla el ledger o el outbox, se revierte el alta | Fija `currentLives = initialLives` y asienta `INITIAL_CREDIT`. Un índice único impide un segundo `INITIAL_CREDIT` por cuenta. |
| `LivesLedgerWriteService.recordChallengeDeduct(accountId, livesAfter, challengeId, ...)` | Persona 6, al resolver un `life_hold` con `CHALLENGE_FAILED` | La de Persona 6, con la cuenta y el hold ya bloqueados | Solo asienta `CHALLENGE_DEDUCT` (−1) y su outbox. **No** vuelve a descontar: los contadores ya los movió Persona 6. |
| `LifeCreditService.applyRecoveryCredit(eventId, accountId, challengeId)` | Persona 7 | La de Persona 7, que es dueña de la idempotencia | Exige `currentLives = 0`, acredita +1 y asienta `CHALLENGE_RECOVERY_CREDIT`. |
| `LifePurchaseConfirmedHandler.handle(...)` | El despacho común, por `LifePurchaseConfirmedInboundHandler` | Propia: `registerIfAbsent` y el crédito juntos | Acredita `min(quantity, max(0, maxLives − currentLives))`, incluso 0, y asienta `LIFE_PURCHASE_CREDIT`. |

## Quién modifica cada contador

| Operación | `currentLives` | `reservedLives` | `totalLivesLost` | Asiento |
|---|---|---|---|---|
| Alta de cuenta | Persona 3 (`initialLives`) | — | — | `INITIAL_CREDIT` (Persona 3) |
| Reserva / liberación de un hold | — | Persona 6 | — | Ninguno |
| Desafío perdido | Persona 6 (−1) | Persona 6 (−1) | Persona 6 (+1) | `CHALLENGE_DEDUCT` (Persona 3) |
| Recuperación | Persona 3 (0 → 1) | — | — | `CHALLENGE_RECOVERY_CREDIT` (Persona 3) |
| Compra | Persona 3 (+delta, puede ser 0) | — | — | `LIFE_PURCHASE_CREDIT` (Persona 3) |
| Conciliación | Nunca | Nunca | Nunca | Ninguno: solo diagnostica |

## Eventos e idempotencia

| Entrada | Tópico | Dueño de la idempotencia | Mal formado |
|---|---|---|---|
| `LIFE_PURCHASE_CONFIRMED` | `market.events` (compartido con `ITEM_CONFIRMED` de Persona 5) | Persona 3, variante de evento: `registerIfAbsent` y, si es duplicado, se descarta. Cuenta inexistente o inactiva: `LIFE_PURCHASE_REJECTED` con el patrón de rechazo de Persona 8 | `MalformedInboundEventException` en el adaptador, directo al DLT |
| `STUDENT_ENROLLED` (inicialización) | `courses.events` | Persona 1 | Persona 1 |
| `CHALLENGE_COMPLETED` (pérdida y recuperación) | `challenges.events` | Persona 7 | Persona 7 |

Todo asiento de vidas publica `LIFE_CREDITED` o `LIFE_DEBITED` por el outbox común, en la misma transacción que el asiento.

Persona 3 no tiene ningún `@KafkaListener` propio.

## Verificación de los criterios de cierre (plan, apartado 27)

Revisión del diff de la rama contra `develop` y del código de Persona 3 ya mergeado:

- [x] Dobles solo en tests: no hay ninguna clase `Fake`, `Stub` ni `InMemory` en `src/main`.
- [x] Sin escrituras a tablas ajenas: los servicios de vidas usan las interfaces de Persona 1 (`AccountAccessService`, `LifeParametersProvider`) y de Persona 8. No hay SQL propio fuera de `lives_ledgers`.
- [x] Sin inicializaciones dobles (índice único de `INITIAL_CREDIT`) ni débitos dobles (Persona 3 no descuenta en `recordChallengeDeduct`).
- [x] Sin listeners duplicados de los eventos de liquidación: los únicos `@KafkaListener` son los comunes (`InboundEventsListener`, `CoursesEventsListener`, `AdministrationEventsListener`).
- [x] Sin publicaciones contables duplicadas: un asiento, un evento, en la misma transacción.
- [x] Sin correcciones automáticas por conciliación.
- [x] El diff toca archivos de vidas (código, tests, migración y documentación de Persona 3) y, fuera de vidas: `application.properties`, el AsyncAPI, el modelo (§4.a.b.b), `CLAUDE.md` (un pendiente), el handoff de Persona 8 y el relevamiento de la #71 (las filas de vidas), casos nuevos en `InboundHandlersTest` (el test compartido de adaptadores) y `AuditLogCapture` (helper de test en `support`). No cambia código de otros módulos.

## Pruebas

| Comando | Qué corre | Docker |
|---|---|---|
| `./mvnw verify` | Todo, con Checkstyle y PMD | Sí |
| `./mvnw -Dtest='InboundHandlersTest#lifePurchase*' test` | Adaptador de la compra | No |
| `./mvnw -Dtest=LivesPurchaseIntegrationTest test` | Compra contra MySQL (Entrega D) | Sí |
| `./mvnw -Dtest=LivesPurchaseDispatchIntegrationTest test` | Compra por el despacho real (J.89) | Sí |

Resultado del 2026-10-01: ver el informe de cierre al final.

**No cubierto:**
- No hay ningún test contra un broker de Kafka real para `market.events`. El despacho se prueba entregándole el mensaje tal como lo haría el listener común.

B.18 (dos altas concurrentes) quedó cubierto en esta entrega con `concurrentEnrollmentsInitializeOnce`, en `LivesLedgerWriteIntegrationTest` (ver Entrega C).

## Estado de la integración (2026-10-03)

Al mergear, **el handler de la compra queda activo en la plataforma**, no es un cambio inerte:
- `app.lives.purchase.enabled=true` en `application.properties`.
- El listener común está apagado por defecto en el repo (`KAFKA_CONSUMERS_ENABLED:false`), pero `.tpi/platform/docker-compose.yml` lo prende en la plataforma.
- **Mercado ya publica `LIFE_PURCHASE_CONFIRMED`** en `market.events` desde su PR #78 (mergeada el 2026-10-02), con un payload compatible con el adaptador.

**Lo que hoy frena el tráfico real son dos pasos previos de la orden en Mercado, no la compra.** Mercado publica el evento recién cuando la orden se confirma, y antes de eso toda orden, las de vidas incluidas, pasa por dos idas y vueltas con Accounting que todavía no funcionan:
1. **El cobro (holds de monedas).**
   - En Accounting los comandos de holds están prendidos para la compra directa (`app.holds.commands.enabled=true`, N1.1 de Persona 4, probado contra un broker real), con el reenvío de respuestas de `CommandReplyProcessor` (#93; antes `OutboxHoldReplyResender`, #102). El PR que los prende (#120) se mergeó después de que Mercado cerrara tpi-market#114 (2026-10-07, vía su #116), que Persona 4 toma como confirmación de que sus #88, #95 y #103 están integradas.
   - Los tópicos ya coinciden: Mercado usa `accounting.events` desde su #88 (2026-10-04), el mismo que Accounting atiende por el despacho común.
2. **El aprovisionamiento del ítem.** Después del hold, Mercado pasa toda orden por `ITEM_PROVISION_REQUESTED` y espera la confirmación antes de confirmarla, sin un caso especial para `LIFE` (`OrderItemProvisionServiceImpl` y `OrderConfirmationServiceImpl` en su `develop`). Ese ida y vuelta va por `inventory.items.commands` / `inventory.items.events`, que Accounting no consume.

Mientras falte cualquiera de los dos, la compra de vidas no llega. Hay que resolverlo con Mercado: los holds con Persona 4, y para el aprovisionamiento, que Mercado saltee ese paso en las órdenes `LIFE` (una vida no es un ítem del inventario) o que se acuerde quién lo responde.

Cuando los dos pasos funcionen, la compra se acredita sin cambios de nuestro lado. Dos efectos quedan abiertos hasta que Mercado implemente lo que le falta de las propuestas de Accounting del 2026-10-03, que se mantienen como nuestra posición:
- **Tope:** Mercado no valida el máximo antes de crear el hold (su PR #78 dice que no lo va a hacer). Una compra con la cuenta en el máximo se cobra y acredita 0, sin devolución.
- **Rechazo:** Mercado no escucha `accounting.events`. Una compra sobre una cuenta inexistente o inactiva queda cobrada y sin vidas, con un `LIFE_PURCHASE_REJECTED` que nadie lee. Solo la resuelve un ADMIN con la reversión del débito.

**Por qué el flag queda prendido igual:** si se apaga, el despacho común no tiene handler para `LIFE_PURCHASE_CONFIRMED` y, como a todo `eventType` sin handler, lo ignora y confirma el offset. Cada compra ya cobrada que llegue se perdería sin dejar rastro, ni siquiera en el DLT. Prendido, acredita, y si rechaza queda el rechazo en el outbox (decisión del 2026-10-03).

## Pendientes

Persona 3 **no** está "completamente integrada" en el sentido del plan (apartado 27). Lo que falta no depende solo de Persona 3:

| Pendiente | Responsable | Condición para integrarlo |
|---|---|---|
| Circuito de holds de monedas con Mercado | Persona 4 + Mercado | `app.holds.commands.enabled` ya está en `true` para la compra directa (N1.1, #120, mergeada después de que Mercado cerrara tpi-market#114, tomado como confirmación de sus #88, #95 y #103). Los tópicos ya están alineados desde la #88 de Mercado (2026-10-04). Sin el cobro, Mercado no publica la compra (ver "Estado de la integración"). |
| Aprovisionamiento en las órdenes de vidas | Mercado + Persona 5 | Mercado pasa toda orden por `ITEM_PROVISION_REQUESTED` (`inventory.items.commands` / `inventory.items.events`), que Accounting no consume. Para `LIFE`, Mercado debería saltear ese paso, o hay que acordar quién lo responde. Sin eso, la compra de vidas tampoco llega. |
| Historial de vidas (Entrega E) | Persona 1 | **Resuelto (2026-10-10):** Persona 1 prendió `app.accounts.queries-enabled` en prod (#187) y el historial se prendió ahí también (#194, G12-HU82 T02). Falta probarlo en la mesh, junto con la autorización contra Cursos. La mesh corre con el perfil `prod` (#252), donde los dos flags ya están en `true`, así que no hace falta prender nada. |
| Validación del máximo en Mercado (resuelta) | Mercado (Tema 09) | Mercado ya emite `LIFE_PURCHASE_CONFIRMED` (PR #78), ya usa los mismos `orderId`, `studentId` y `courseId` que en el hold y no pone tope a la cantidad. Desde su PR #97 (2026-10-04) también **valida el máximo antes de crear el hold**: las tres propuestas de Accounting del 2026-10-03 quedan cumplidas. Queda el caso residual de un máximo que baja, o de otra acreditación, entre ese chequeo y el crédito; lo muestra la métrica de la compra. Detalle en la Entrega D. |
| ¿El `eventId` es estable por orden? | Mercado | Su #78 dice que el outbox conserva el `eventId` en los reintentos. Igual, una misma orden con otro `eventId` acredita una sola vez (guarda por `orderId` e índice único, ver la Entrega D). |
| `LIFE_CREDITED` con 0 vidas | Mercado | Con la cuenta en el máximo se asienta un delta 0 y sale `LIFE_CREDITED` con `livesAwarded = 0`. Cumple "asentar el delta real"; falta confirmar con Mercado que lo esperan así. |
| Escuchar `LIFE_PURCHASE_REJECTED` | Mercado + Tema 11 | Implementado de nuestro lado: una compra sobre una cuenta inexistente o inactiva no acredita y publica el rechazo (`ACCOUNT_NOT_FOUND` o `ACCOUNT_INACTIVE`), sin reintentos. La devolución la pide un ADMIN por reversión. Mercado todavía no escucha `accounting.events`; falta además avisar a Tema 11. Detalle en la Entrega D. |
| `created_user` cuando no hay una persona detrás | Equipo | Definir el UUID fijo de "sistema" (`CLAUDE.md`, Pendientes). |
| `courseId` del evento frente a `courseCohortId` | Personas 1 y 6 | Confirmar la equivalencia. |
| Largo de `source_reference_id` (`CHAR(36)`) | Mercado, Motor y Cursos | Confirmar que `orderId`, `challengeId` y `enrollmentId` nunca superan 36 caracteres. |
| Reversión de vidas | Equipo | Fase 2. No se implementa ahora (ver Entrega F). |

### Auditoría de la compra (migrada)

Desde 2026-10-06 (G12-HU19, T09) las tres líneas de la compra salen por `AuditLogger`, con el formato común de `docs/observability/audit.md`, y ya no están en la lista de excepciones de `AuditLoggerSingleWriterTest`. Cambian tres cosas respecto de las provisorias:
- **Se escriben después del commit** (`record`). Una compra que se revierte no deja línea; antes la dejaba sin un cambio detrás.
- **El actor es Mercado:** `actorType=SERVICE` con el `producer` del evento, como en los comandos de holds y la reversión de monedas. Sin `producer`, `SYSTEM`. Por eso `applyPurchaseCredit` recibe el `sourceService`.
- **La orden va en `reference`**, y el motivo en `reason`, como código.

| Acción | Dónde | Resultado y motivo | Campos y detalles |
|---|---|---|---|
| `LIFE_PURCHASE_CREDITED` | `LivesPurchaseServiceImpl.applyPurchaseCredit`, después del asiento | `SUCCESS` | `accountId`, `reference` (orden); `entryId`, `eventId`, `purchased`, `applied` (también 0), `livesAfter`, `maxLives` |
| `LIFE_PURCHASE_DUPLICATE_ORDER` | `LivesPurchaseServiceImpl.applyPurchaseCredit`, cuando la orden ya había acreditado y no se escribe nada | `DUPLICATE`, `ORDER_ALREADY_CREDITED` | `accountId`, `reference` (orden); `eventId`, `purchased` |
| `LIFE_PURCHASE_REJECTED` | `LifePurchaseConfirmedHandlerImpl`, en la transacción del rechazo y solo si se publica | `REJECTED`, `ACCOUNT_NOT_FOUND` o `ACCOUNT_INACTIVE` | `reference` (orden), sin `accountId` porque la cuenta puede no existir; `eventId` (el de la compra), `studentId`, `courseId`, `quantity` |

**Pruebas:** `LivesPurchaseIntegrationTest` (`purchaseLeavesAnAuditLineWithTheAppliedDelta`, `sameOrderWithAnotherEventIdCreditsOnce`, `missingAccountIsRejected` y `laterFailureRollsBackTheCredit`, que verifica que una compra revertida no deja línea) y `LifePurchaseConfirmedHandlerImplTest` (campos del rechazo, un rechazo ya registrado no deja otra línea, y el `producer` llega al servicio).

### Auditoría de la pérdida, la conciliación y la recuperación (migrada)

El relevamiento de la PR #71 listaba como acciones críticas sin línea en `accounting.audit` la pérdida y la compra de vida, y la conciliación de vidas pedida por un ADMIN. Desde 2026-10-03 tuvieron líneas provisorias; la compra se migró el 2026-10-06 (ver arriba), y la pérdida y la conciliación el 2026-10-07, junto con una línea nueva para la recuperación (G12-HU18 T10). Con eso, `AuditLoggerSingleWriterTest` ya no tiene excepciones.

| Acción | Dónde | Actor | Campos y detalles |
|---|---|---|---|
| `LIFE_CHALLENGE_DEDUCTED` | `ChallengeAttemptSettler` (la liquidación, que llama el orquestador), después de resolver el hold con `CHALLENGE_FAILED`; con escudo no hay línea | `SERVICE` con el `producer` del evento de Motor | `accountId`, `reference` (el attempt id de Motor); `eventId`, `lifeHoldId` |
| `LIFE_RECOVERY_CREDITED` | `ChallengeAttemptSettler`, con el asiento que devuelve `LifeCreditService.applyRecoveryCredit` | `SERVICE` con el `producer` del evento de Motor | `accountId`, `reference` (el attempt id de Motor); `eventId`, `entryId`, `livesAfter` |
| `LIVES_RECONCILIATION_REQUESTED` | `LivesReconciliationServiceImpl.requestCohortReport`, con el reporte ya armado (hasta la #190, en el controller) | `USER` con rol `ADMIN` (el `X-User-Id`) | `reference` (la cohorte); `batchSize`, `accounts`, `discrepancies`, `inconclusive` |

Qué cambió respecto de las provisorias:
- **Después del commit** (`record`): un débito o una recuperación que se revierten no dejan línea. Antes quedaba escrita sin un cambio detrás.
- **Formato común:** la cohorte y el intento van en `reference`, y el actor en `actorType`/`actor`/`role`.
- **Recuperación rechazada:** una recuperación con vidas (`InvalidRecoveryStateException`) es un fallo técnico y no deja línea.
- **La liquidación escribe la pérdida y la recuperación** (review de la #146, en `ChallengeAttemptSettler`): es la que conoce el `producer` y el `eventId` del evento de Motor, así que las dos salen con Motor como actor, igual que el resto de las líneas de la misma liquidación. El escritor del ledger y `LifeCreditServiceImpl` ya no auditan; `applyRecoveryCredit` devuelve el asiento para que la liquidación arme la línea. El armado está en `LifeSettlementAuditEvents`.

**Límites conocidos:**
- **Usuario de sistema:** `SYSTEM` usa `SystemActor.systemUserId()`, que en `CLAUDE.md` sigue siendo provisorio.
- **Traza:** las líneas que nacen de Kafka llevan la traza del header `traceparent` si el productor la manda (A1.1, #106; sección 12 de `persona-8-handoff.md`).

**Pruebas:**
- `LivesAuditSettlementMySqlIntegrationTest` (5 tests, por el camino real: Motor reserva por HTTP y cierra por `challenges.events`, contra MySQL): un desaprobado deja una sola línea de pérdida con Motor como actor, el `eventId` y el `lifeHoldId`; un fallo **después** de tomar la vida no deja línea (fija que sale con el commit: con `recordNow` ese test falla); un escudo que absorbe el desaprobado no deja línea; una recuperación aprobada deja una sola línea con el `entryId` real del ledger; y una recuperación revertida no deja ninguna.
- `LivesLedgerWriteIntegrationTest.challengeDeductOnlyRecords` verifica que el escritor asienta sin auditar, y `settlementFailureRollsBackTheDeduct` que un débito revertido no deja asiento.
- `LifeCreditServiceImplTest` verifica que `applyRecoveryCredit` devuelve el asiento sin escribir línea, y que una recuperación rechazada (`InvalidRecoveryStateException`) no asienta.
- `LivesReconciliationIntegrationTest.adminReadsCohortReport` verifica la del reporte del ADMIN.

Queda afuera el vencimiento de un life hold, que la #71 también le asignaba a Persona 3: ese código era de Persona 6 (`LifeHoldExpirationScheduler`) y la #97 lo eliminó, porque los life holds ya no vencen por tiempo.

## Informe de cierre (plan, apartado 28)

1. **Qué se implementó:** el ledger de vidas (B), el escritor y la inicialización (C), la compra (D), el historial (E), la conciliación (F) y la conexión al despacho común (D y G). La recuperación usa el escritor de C y la llama Persona 7.
2. **Archivos y migraciones:** ver la tabla "Archivos" de cada entrega. Las migraciones de vidas son `V3__create_lives_ledgers.sql` y `V20260925122321__lives_ledgers_integrity.sql`.
3. **Contratos para Personas 1 y 6:** `InitialLivesPort.initialize` y `LivesLedgerWriteService.recordChallengeDeduct` (ver "Contratos que usan otras personas").
4. **Quién modifica cada contador:** ver la matriz.
5. **Compras con delta cero:** se asientan igual, con `quantity = 0`, y el evento informa 0 vidas acreditadas. Una cuenta por encima del máximo (porque Backoffice lo bajó) también acredita 0, sin recortar ni debitar.
6. **Reversión:** ninguna política de vidas está soportada. Todo queda en Fase 2.
7. **Ledger, outbox y rollback:** asiento, evento, contador e idempotencia comparten la transacción. `laterFailureRollsBackTheCredit` (D) y `enrollmentFailureRollsBackEverything` (C) lo verifican contra MySQL.
8. **Pruebas ejecutadas:** `./mvnw verify` completo (ver "Pruebas").
9. **Pruebas no ejecutadas:** contra un broker de Kafka real.

## Auditoría de la liberación de life holds por baja (G12-HU08 T12)

Cuando una cuenta se da de baja, `LifeHoldDeactivationAdapter` (Persona 6) libera sus life holds `PENDING` con `ACCOUNT_DEACTIVATED`. Desde 2026-10-08 esa liberación deja una línea en `accounting.audit`, con `AuditLogger.record`: sale con el commit de la baja, y si la baja se revierte no queda.

| Acción | Actor | `reference` | Detalles |
|---|---|---|---|
| `LIFE_HOLDS_RELEASED_BY_DEACTIVATION` | `SERVICE` con el `producer` de Cursos (desmatriculación) o `SYSTEM` (archivado) | el `eventId` del `STUDENT_UNENROLLED`, o `-` en el archivado | `deletionReason`, `released` (cuántos holds se liberaron) |

- **Una línea por baja, no una por hold**, y solo si se liberó al menos uno. Cada hold ya tiene su `LIFE_HOLD_RELEASED` en el outbox y su fila en `life_holds_audit`.
- **El actor llega por el puerto:** `AccountDeactivationContext` (motivo, `eventId` y `producer`) lo arma quien dispara la baja y viaja por `AccountDeactivationResources.release` hasta `AccountLifeReservationsPort` y `AccountCoinReservationsPort`. La desmatriculación (`AccountLifecycleServiceImpl`) lo arma con el evento de Cursos. El archivado (`AccountArchiveUnitImpl`) lo arma sin `producer`, porque lo corre un job que también se reanuda después de un reinicio y no guarda el `producer` del evento de archivado. Sí guarda su `eventId` (`cohort_archive_jobs.archive_event_id`), pero todavía no llega hasta el adaptador: en el archivado la línea sale con `reference` en `-` (queda para otra PR, review de la #155).
- **Monedas:** el contexto también llega a `CoinHoldDeactivationAdapter`, que por ahora no lo usa. Queda listo para su línea, la G12-HU08 T11 de Nacho.

**Pruebas:**
- `LifeHoldDeactivationAdapterTest`: los campos de la línea en la desmatriculación y en el archivado, sin línea cuando no hay holds y sin línea cuando la baja se corta por un descuadre.
- `AccountDeactivationMySqlIntegrationTest`, por el camino real contra MySQL: un `STUDENT_UNENROLLED` deja una sola línea con Cursos como actor; el archivado la deja con `SYSTEM`; y una baja que falla en inventario, después de liberar los holds, no deja ninguna.

## Métricas de la reserva (G12-HU32 T19)

`accounting.challenges.reservations` (en Prometheus, `accounting_challenges_reservations_total`): un counter de cada pedido de reserva de Motor (`POST .../challenge-reservations`), con los tags `result` y `reason`. Vive en `ChallengeReservationMetrics`. Nació como `accounting.lives.reservations` en la #186 y pasó a `challenges` en la #190, por un menor de la review de Flor sobre la #186: cuenta también las reservas sin vida en juego, que solo reservan ítems, y queda al lado de `accounting.challenges.liquidation`. No llegó a ningún ambiente con el nombre viejo.

| `result` | `reason` | Cuándo | Dónde se cuenta |
|---|---|---|---|
| `created` | `none` | Una reserva nueva: el hold de vida (si hay vida en juego) y los ítems | `ChallengeReservationServiceImpl`, después del commit |
| `retried` | `none` | Motor retomó un intento cuyo hold sigue `PENDING` y recibe la misma reserva | `ChallengeReservationServiceImpl`, después del commit |
| `rejected` | `account_not_found`, `account_inactive`, `insufficient_lives`, `challenge_already_resolved`, `item_not_available`, `reservation_in_progress`, `invalid_request` | El mismo `reason` que recibe Motor en la respuesta | `ChallengeReservationExceptionHandler`, en el momento |

- **Por qué importa el motivo:** Motor no lo lee. Cualquier rechazo termina de su lado en un 503 "the attempt was not started" (`GatewayChallengeReservationClient`, `develop` `46ae0fb`). Este contador es el único lugar donde se ve por qué no arrancan los intentos.
- **Un mismo enum para la respuesta y el tag:** el handler arma el `reason` de la respuesta con `ChallengeReservationMetrics.Reason`, así que el texto que recibe Motor y el tag no pueden diferir.
- **Cuándo hay reintento:** Motor llama a la reserva cada vez que se inicia o se retoma un intento (`AttemptResumption.resume`). Si un intento quedó en `PROVISIONING`, por ejemplo porque falló el aprovisionamiento, el siguiente inicio vuelve a pedir la reserva con el mismo `attemptId`: eso es `retried`.
- **Límite conocido:** sin vida en juego no hay hold que delate un reintento, así que ese caso cuenta como `created` (es el riesgo R5 de `accounting-modelo.md`, 4.b.b.b).
- **No se cuentan los errores técnicos:** un 500 ya lo muestran las métricas HTTP del dashboard.
- **Recuperación:** Motor no pide reserva para un intento de recuperación (`RECOVERY`), así que nunca llega con `challengeType = LIVES`.
- **Todas las series existen en 0 desde el arranque,** para que `increase()` vea el primer pedido de cada pod.

**Paneles:** "Reservas de desafío" (por `result`) y "Reservas rechazadas por motivo" (por `reason`), en la fila **Desafíos** del dashboard "Accounting".

**Pruebas:**
- `ChallengeReservationMetricsTest`: el nombre, los tags exactos, las 9 series en 0, que `created` y `retried` esperan el commit, y que una reserva revertida no suma.
- `ChallengeReservationServiceImplTest`: una reserva nueva cuenta `created`, un reintento cuenta `retried`, y un rechazo no lo cuenta el servicio.
- `ChallengeReservationEndpointMySqlIntegrationTest`, por el endpoint real contra MySQL: una reserva y su reintento, un `INSUFFICIENT_LIVES` que se cuenta con su motivo y no como creada, y un cuerpo ilegible que se cuenta como `invalid_request`.
