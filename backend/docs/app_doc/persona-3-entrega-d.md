# Persona 3 — Entrega D: crédito por compra de vidas

## Alcance

La Entrega D del plan cubría "recuperación y compra". **Esta entrega implementa solo la compra** (`LIFE_PURCHASE_CONFIRMED` de Mercado, `accounting-modelo.md` §4.a.b.b).

La recuperación ya no es de Persona 3 (ver Entrega A): la coordina Persona 7 y su crédito vive en `LifeCreditService.applyRecoveryCredit` / `LifeCreditServiceImpl`, en la PR #30 (`feature/challenges-results`). Entra por `CHALLENGE_COMPLETED` con `challenge_type = LIVES` y usa el escritor de la Entrega C. No se duplica acá.

## Archivos

| Archivo | Qué es |
|---|---|
| `listeners/lives/LifePurchaseConfirmedInboundHandler.java` | Adaptador del despacho común para `market.events`: reclama `LIFE_PURCHASE_CONFIRMED`, lee el payload y lo manda al DLT como mal formado si está incompleto, si un identificador supera 36 caracteres o si la cantidad no es un entero positivo. |
| `services/lives/LivesPurchaseService.java` + `services/impl/lives/LivesPurchaseServiceImpl.java` | `applyPurchaseCredit(eventId, studentId, courseId, orderId, quantity)`: bloquea la cuenta, descarta una orden que ya acreditó, trunca al máximo de PAR-12 y asienta el delta real. |
| `repositories/lives/LivesLedgerRepository.java` + `JpaLivesLedgerRepository.java` | `existsPurchaseCredit(orderId)`: si una orden ya tiene su `LIFE_PURCHASE_CREDIT`. |
| `db/migration/V20261004015104__lives_ledgers_purchase_order_unique.sql` | Índice único funcional: un solo `LIFE_PURCHASE_CREDIT` por `orderId`. |
| `services/lives/LifePurchaseConfirmedHandler.java` + `services/impl/lives/LifePurchaseConfirmedHandlerImpl.java` | Handler idempotente del evento, con el patrón de rechazo de Persona 8: el intento (`registerIfAbsent` y crédito) en su transacción, y `LIFE_PURCHASE_REJECTED` en otra si la cuenta no existe o está inactiva. |
| `dtos/lives/LifePurchaseConfirmed.java` | Payload del evento (`studentId`, `courseId`, `orderId`, `quantity`). |
| `dtos/lives/LifePurchaseRejected.java` + `dtos/lives/LifePurchaseRejectionReason.java` | Payload y motivos del rechazo (`ACCOUNT_NOT_FOUND`, `ACCOUNT_INACTIVE`). |
| `services/lives/LivesMetrics.java` | Contador `accounting.lives.purchase` por resultado, que se cuenta después del commit (ver "Métricas"). |
| `exceptions/lives/InvalidLivePurchaseException.java` | Cantidad no entera o no positiva, u `orderId`/identidad faltante. |
| `test/.../lives/LivesPurchaseIntegrationTest.java` | 16 tests contra MySQL 8, con cuentas, PAR-12, idempotencia y outbox reales. |
| `test/.../lives/LifePurchaseConfirmedHandlerImplTest.java` | Fronteras de transacción: qué es rechazo de negocio y qué es fallo técnico. |

## Flags

Todo va detrás de `app.lives.purchase.enabled`, que está prendido en `application.properties` (en el código el default es apagado). Necesita también `app.lives.writer.enabled=true`, porque usa el escritor de la Entrega C.

El mensaje llega por el listener común de los tópicos compartidos (`accounting.messaging.consumers-enabled`). En el repo está **apagado por defecto** (`${KAFKA_CONSUMERS_ENABLED:false}`), para que nadie consuma del bus compartido desde su máquina. En la **plataforma está prendido**: `.tpi/platform/docker-compose.yml` pone `KAFKA_CONSUMERS_ENABLED` en `true`. O sea que, una vez mergeado y desplegado, el handler consume `market.events` en la plataforma. Qué frena hoy el tráfico real está en la Entrega G, "Estado de la integración".

## Flujo

El despacho común valida el sobre y le entrega el mensaje a `LifePurchaseConfirmedInboundHandler`. El adaptador revisa primero los tipos JSON del contrato: los tres identificadores tienen que ser texto y `quantity` un entero JSON (no se aceptan `"2"`, `2.0` ni `1e2`). Después exige `studentId`, `courseId` y `orderId` no vacíos y de 36 caracteres como máximo (las columnas donde terminan son `CHAR(36)`), y una `quantity` positiva que entre en un `int`. Un campo desconocido se ignora, para que un agregado de Mercado no mande al DLT una compra ya cobrada. Si algo no cumple, lanza `MalformedInboundEventException` y el mensaje va directo a `market.events.DLT`, sin reintentos. Después llama al handler.

`handle(eventId, eventType, sourceService, purchase)` no lleva `@Transactional`: arma el intento con un `TransactionTemplate`, como pide la sección 10 de `persona-8-handoff.md`.

1. Vuelve a validar que `quantity` sea un entero positivo, como defensa si alguien lo llama sin pasar por el adaptador. Llega como número crudo (`BigDecimal`) para que `1.5` se rechace en lugar de truncarse a `1`.
2. **Intento**, en su transacción: `ProcessedEventRepository.registerIfAbsent` (Persona 8). Si devuelve `0`, se descarta el mensaje. Es un evento de consecuencia: no guarda `resultPayload`.
3. `applyPurchaseCredit` (`MANDATORY`, dentro del intento):
   1. `AccountAccessService.lockByKey(studentId, courseId)` (`SELECT ... FOR UPDATE`).
   2. **Orden repetida:** si ya existe un `LIFE_PURCHASE_CREDIT` con ese `orderId` (`existsPurchaseCredit`), no acredita ni escribe asiento ni evento. Deja la línea `LIFE_PURCHASE_DUPLICATE_ORDER` en `accounting.audit`, y el mensaje queda procesado. Pasa si Mercado reenvía la misma orden con otro `eventId`: la idempotencia del mensaje es por `eventId` y no lo detecta. Va antes de `requireActive()` para que una orden ya acreditada no se rechace por una baja posterior. La red de seguridad en la base es el índice único `uq_lives_ledgers_purchase_order`.
   3. `requireActive()` y `LifeParametersProvider.current()`: una sola instantánea de PAR-12.
   4. Calcula `delta = min(quantity, max(0, maxLives − currentLives))` y `livesAfter = currentLives + delta`.
   5. `setCurrentLives(livesAfter)` y `saveLocked`.
   6. `recordCreditEntry(..., LIFE_PURCHASE_CREDIT, orderId, SystemActor)`: asiento y `LIFE_CREDITED` en el outbox, en la misma transacción.
   7. Línea `LIFE_PURCHASE_CREDITED` en `accounting.audit` por `AuditLogger`, después del commit, con Mercado (el `producer`) como actor, la orden como `reference` y lo pedido y lo acreditado como detalles (`docs/observability/audit.md`). Una orden repetida deja `LIFE_PURCHASE_DUPLICATE_ORDER` (`DUPLICATE`, `ORDER_ALREADY_CREDITED`) y un rechazo, `LIFE_PURCHASE_REJECTED` (`REJECTED`, con el motivo).
4. **Rechazo**, solo si el intento lanzó `AccountNotFoundException` o `AccountInactiveException`: el intento ya se revirtió entero, incluida la idempotencia. En una transacción nueva (`REQUIRES_NEW`) se vuelve a hacer `registerIfAbsent` del mismo `eventId`; si da `1`, se escribe `LIFE_PURCHASE_REJECTED` en el outbox y su línea en `accounting.audit`, y si da `0` otra entrega ya lo resolvió y se descarta. No hay reintentos. Ver "Rechazo de la compra".

No toca monedas, holds, `reservedLives` ni `totalLivesLost`, y no consulta datos de Mercado.

### Rechazo de la compra

`LIFE_PURCHASE_REJECTED` sale por `accounting.events`, con `eventId` propio, `aggregateType = LIVES_LEDGER` (el agregado de vidas que ya rutea a `accounting.events`), `aggregateId = orderId` y key `studentId:courseId`. Payload:

```json
{
  "correlationId": "<eventId del LIFE_PURCHASE_CONFIRMED>",
  "orderId": "ord-1",
  "studentId": "stu-1",
  "courseId": "crs-1",
  "quantity": 2,
  "reason": "ACCOUNT_INACTIVE",
  "message": "<detalle>"
}
```

Es la propuesta enviada a Mercado el 2026-10-03, más `correlationId`, que llevan también `LIQUIDATION_REJECTED` y las respuestas de reversión de monedas. Falta que Mercado y Tema 11 la confirmen. La devolución de las monedas no es automática: la pide un ADMIN desde BackOffice como reversión del `DIRECT_PURCHASE_DEBIT` de la orden.

### Ejemplos (`maxLives = 3`)

| Antes | Compra | Asiento `quantity` | `livesAfter` | `livesAwarded` del evento |
|---:|---:|---:|---:|---:|
| 1 | 1 | +1 | 2 | 1 |
| 2 | 5 | +1 | 3 | 1 |
| 3 | 1 | 0 | 3 | 0 |
| 5 | 1 | 0 | 5 | 0 |

La compra con la cuenta al máximo **no es un error**: se inserta igual el asiento de cantidad cero y el evento informa cero, nunca la cantidad pedida.

### Máximo reducido por Backoffice

Backoffice manda siempre, también cuando **baja** el máximo (decisión del 2026-09-27, PR de PAR-12 `feature/life-parameters-backoffice-contract`, que actualiza `CLAUDE.md` y el modelo). Una cuenta que queda por encima del tope **conserva sus vidas**: no se debita ni se asienta nada. Por eso `currentLives > maxLives` es un estado válido. La compra acredita 0 igual que con la cuenta justo en el máximo: registra `LIFE_PURCHASE_CREDIT` con cantidad cero y el mensaje queda procesado. Nunca recorta `currentLives` ni lo convierte en débito.

## Errores

| Caso | Excepción | ¿Queda en `processed_events`? |
|---|---|---|
| Payload ilegible o incompleto; identificador de más de 36 caracteres; cantidad no positiva, fraccionaria o ausente (por Kafka) | `MalformedInboundEventException`, desde el adaptador | No: va directo al DLT |
| Lo mismo, llamando al handler o al servicio sin pasar por el adaptador | `InvalidLivePurchaseException` | No |
| Cuenta inexistente | `AccountNotFoundException` (común, Persona 1) → `LIFE_PURCHASE_REJECTED` con `ACCOUNT_NOT_FOUND` | Sí, sin reintentos |
| Cuenta inactiva | `AccountInactiveException` (común, Persona 1) → `LIFE_PURCHASE_REJECTED` con `ACCOUNT_INACTIVE` | Sí, sin reintentos |
| PAR-12 inutilizable | `LifeParametersUnavailableException` (Persona 1) | No |
| Falla el ledger o el outbox | La excepción técnica original | No: se revierte todo el crédito local |

Un mensaje mal formado se rechaza en el adaptador, antes de abrir la transacción, y va directo a `market.events.DLT`: es un tipo que Accounting atiende y llegó mal armado, y reintentarlo no lo arregla.

La cuenta inexistente o inactiva es un rechazo de negocio: reintentarla no la arregla, así que se rechaza una sola vez, con un evento que Mercado puede escuchar, y el mensaje queda procesado. Revertir el intento no deshace el cobro, que es una etapa anterior: por eso el rechazo existe, para que Mercado se entere.

**El rechazo es definitivo para ese `eventId`, a propósito.** No hay un caso en que la cuenta "llegue después": Mercado solo cobra creando un hold, y crear un hold exige una cuenta activa (`createHold` hace `requireActive()`). Entonces la cuenta ya existe al momento de la compra:
- **Inexistente:** solo puede pasar si el evento trae otro `studentId` o `courseId` que el hold, o sea un error de datos que un reintento no arregla.
- **Inactiva:** la cuenta se dio de baja entre el cobro y el evento. Desde la #89 la baja libera los holds pendientes, así que este caso ya puede pasar.

**Devolución sin resolver:** en los dos casos las monedas ya se cobraron, y la única vía de devolución es una `COINS_REVERSAL` pedida por un ADMIN, que exige cuenta activa. Con la cuenta inactiva no hay salida mientras el alumno no se rematricule. Es una decisión de negocio pendiente, anotada en `CLAUDE.md`.

El resto de los casos son fallos técnicos: se revierte la transacción completa, incluida la idempotencia, y con la política de reintentos del contrato de Kafka (v5: 3 intentos cada 2000 ms) el mensaje termina en `market.events.DLT` si sigue fallando.

## Métricas

Sale por `/actuator/prometheus`, en el puerto de management (`8091`), con la convención del plan de Bruno (S5): nombre `accounting.<dominio>.<cosa>` y tags con pocos valores, nunca `studentId`, `accountId`, `eventId` ni `orderId`. El código está en `LivesMetrics`.

| Métrica (como la ve Prometheus) | Tipo | Tags | Qué mide | Dónde se mide |
|---|---|---|---|---|
| `accounting_lives_purchase_total` | counter | `result`: `credited`, `truncated`, `capped`, `duplicate_order`, `account_not_found`, `account_inactive` | Cada `LIFE_PURCHASE_CONFIRMED` que terminó en un resultado de negocio | `LivesPurchaseServiceImpl` (crédito y orden repetida) y `LifePurchaseConfirmedHandlerImpl` (rechazo) |

Qué significa cada resultado:

- `credited`: se acreditó toda la cantidad comprada.
- `truncated`: se acreditó una parte, porque el resto superaba el máximo de PAR-12.
- `capped`: no se acreditó nada, porque la cuenta ya estaba en el máximo o por encima. Es la compra cobrada que acredita 0.
- `duplicate_order`: la orden ya había acreditado con otro `eventId`.
- `account_not_found` y `account_inactive`: se encoló `LIFE_PURCHASE_REJECTED` en el outbox (lo publica el relay cuando el broker confirma).

Para leerla bien:

- **Se cuenta después del commit.** Un fallo técnico revierte la compra y no suma, y por eso sus reintentos tampoco suman. Los mensajes que terminan en el DLT ya los cuenta `accounting_messaging_dlt_total`.
- **La reentrega del mismo `eventId` no suma**: `registerIfAbsent` la descarta antes de la compra, y ya la cuenta `accounting_messaging_inbound_duplicate_total`.

Consulta del panel (tablero de Accounting, lo mantiene Bruno):

| Panel | Consulta |
|---|---|
| Compras de vidas por resultado | `sum by (result) (increase(accounting_lives_purchase_total[1h]))` |

**Para alertar:** si `capped` o `truncated` crecen, hay vidas cobradas que no se acreditan enteras. Mercado valida el tope antes de crear el hold desde su PR #97 (2026-10-04), así que no debería pasar seguido: puede pasar si Backoffice baja el máximo después de ese chequeo (ver "Máximo reducido por Backoffice") o por una carrera entre las vidas que leyó Mercado y el crédito (dos compras seguidas, o una recuperación en el medio). Si crecen `account_not_found` o `account_inactive`, hay compras cobradas que solo puede devolver un ADMIN.

## Crédito inicial y máximo

`InitialLivesAdapter` usa `initialLives` sin truncar, y es correcto. `LifeParameters` (Persona 1) rechaza cualquier instantánea con `initialLives > maxLives`, y `LifeParametersService` rechaza también ese `GLOBAL_CONFIGURATION_CHANGED`. Como la inicialización arranca desde cero, `livesAfter = initialLives ≤ maxLives` siempre. La regla de `CLAUDE.md` sobre truncar aplica a créditos sobre un saldo existente, como esta compra. Agregar un truncado ahí escondería la violación de un invariante de Persona 1.

## Pruebas

| Caso del plan (grupo D) | Test |
|---|---|
| D.29, D.33, D.34, D.35: dentro de la capacidad, `orderId`, sin tocar pérdidas ni monedas | `purchaseWithinCapacityCreditsEverything` |
| D.30: excede la capacidad, registra solo el delta | `purchaseAboveCapacityCreditsOnlyTheDelta` |
| D.31, D.32: al máximo, asiento cero y evento con cero | `purchaseAtMaximumRecordsZero` |
| D.36: la reentrega no duplica | `redeliveryDoesNotDuplicate` |
| La misma orden con otro `eventId` acredita una sola vez, publica un solo `LIFE_CREDITED` y deja la línea de orden repetida | `sameOrderWithAnotherEventIdCreditsOnce` |
| El índice único impide un segundo `LIFE_PURCHASE_CREDIT` para la misma orden, aunque se saltee la guarda | `uniqueIndexRejectsASecondCreditForTheSameOrder` |
| D.37: dos compras concurrentes no superan el máximo | `concurrentPurchasesRespectTheMaximum` |
| D.28: cantidad inválida | `rejectsInvalidQuantities` |
| D.38: `currentLives > maxLives` acredita cero, sin recortar ni debitar | `accountAboveMaximumIsNotClamped` |
| D.39, J.91: cuenta inexistente o inactiva, sin acreditar y con un `LIFE_PURCHASE_REJECTED` (payload, `correlationId`, ruteo) | `missingAccountIsRejected`, `inactiveAccountIsRejected` |
| La reentrega de una compra rechazada no publica un segundo rechazo | `redeliveredRejectionIsNotPublishedTwice` |
| Un fallo técnico no es un rechazo; el rechazo va en una transacción `REQUIRES_NEW` (el test verifica la propagación) y no se repite si otra entrega ya lo registró | `LifePurchaseConfirmedHandlerImplTest` |
| D.40: un fallo revierte el crédito local, y tampoco suma en la métrica | `laterFailureRollsBackTheCredit` |
| Cada compra suma una vez en `accounting.lives.purchase` con su resultado; la reentrega no suma | `eachPurchaseCountsItsResult` |
| Clasificación por resultado y conteo recién después del commit | `LivesMetricsTest` |
| El servicio exige la transacción del handler | `purchaseServiceRequiresTransaction` |
| J.89: el adaptador reclama solo `LIFE_PURCHASE_CONFIRMED` en `market.events` y lee el payload | `InboundHandlersTest.lifePurchaseConfirmedIsRead` |
| D.28 por Kafka: payload incompleto, identificador de más de 36 caracteres o que no es texto, o cantidad que no es un entero JSON positivo (`"2"`, `2.0`, `1e2`), es mal formado y no llega al handler | `InboundHandlersTest.lifePurchaseMalformedPayloadIsRejected` |
| Un campo nuevo en el payload se ignora: no manda al DLT una compra ya cobrada | `InboundHandlersTest.lifePurchaseConfirmedIsRead` |
| Un fallo técnico dentro del intento revierte también la idempotencia y no publica rechazo (MySQL, despacho real) | `LivesPurchaseDispatchIntegrationTest.technicalFailureRollsBackTheWholeAttempt` |

Comando: `./mvnw verify`. Para correr solo la clase de integración: `./mvnw -Dtest=LivesPurchaseIntegrationTest test` (necesita Docker, por Testcontainers). Para los tests del adaptador, que no necesitan Docker: `./mvnw -Dtest='InboundHandlersTest#lifePurchase*' test`.

J.89 se cubre en dos partes. Que el adaptador reclama solo su tipo lo prueba `InboundHandlersTest`, y que el despacho entrega cada `eventType` solo a su handler lo prueba `InboundEventDispatcherTest` (Persona 8). No hay un test contra un broker real con los dos tipos mezclados en `market.events`.

**No cubierto:** D.40 se prueba con un fallo posterior dentro de la misma transacción, no forzando un fallo real del outbox. Demuestra la misma atomicidad, porque asiento, evento, contador e idempotencia comparten la transacción.

## Pendientes

| Pendiente | Responsable | Qué falta |
|---|---|---|
| Validación del máximo en Mercado (resuelta) | Mercado (Tema 09) | **Mercado ya emite `LIFE_PURCHASE_CONFIRMED`** en `market.events` desde su PR #78 (mergeada el 2026-10-02), con un payload compatible con el adaptador: `studentId`, `courseId`, `orderId` (un `Long` que viaja como string) y `quantity` entera ≥ 1, key `studentId` y producer `market-service`. Emite una vez por orden, cuando la orden se confirma. De las propuestas que Accounting le mandó el 2026-10-03, que se mantienen como la posición de Accounting, Mercado **ya cumple** dos: manda los mismos `orderId`, `studentId` y `courseId` que en el comando del hold, y no pone tope a la cantidad (`livesGranted` solo exige ser positivo). **El máximo ya lo valida antes de crear el hold**, desde su PR #97 (mergeada el 2026-10-04, "validación preventiva del tope de vidas antes de crear el hold"): la tercera propuesta también está cumplida. Queda un caso residual, que no es de Mercado: si Backoffice baja el máximo después de ese chequeo, o si otra acreditación entra antes, la compra se cobra y acredita menos (o 0); lo muestra la métrica (`truncated`, `capped`, ver "Métricas"). `equip-summary` es de Persona 5: en el archivo base está apagado (`app.inventory.queries.enabled=false`), pero lo prenden los dos perfiles (`application-dev.properties` y `application-prod.properties`), así que en la plataforma, que corre en `prod`, está disponible. `contratos-kafka` v5 no define el evento. |
| Aprovisionamiento en las órdenes de vidas | Mercado + Persona 5 | Antes de confirmar, Mercado pasa toda orden por `ITEM_PROVISION_REQUESTED` (`inventory.items.commands` / `inventory.items.events`), también las de vidas, y Accounting no consume esos tópicos. Sin resolverlo, la compra no llega aunque los holds funcionen. Ver la Entrega G, "Estado de la integración". |
| `LIFE_CREDITED` con 0 vidas | Mercado | Con la cuenta en el máximo sale `LIFE_CREDITED` con `livesAwarded = 0`, que es el delta real. Falta confirmar con Mercado que lo esperan así. |
| Escuchar `LIFE_PURCHASE_REJECTED` | Mercado + Tema 11 | **Implementado de nuestro lado** (ver "Rechazo de la compra"), con la propuesta enviada a Mercado el 2026-10-03 más `correlationId`, que se mantiene como la posición de Accounting. **Mercado todavía no escucha `accounting.events`**: hasta que lo haga, una compra sobre una cuenta inexistente o inactiva queda cobrada, sin vidas, con un rechazo que nadie lee, y solo la resuelve un ADMIN con la reversión del débito. Falta además avisar a Tema 11 para `contratos-kafka`. |
| Carrera entre la compra y un cambio de PAR-12 | Persona 1 | La compra lee una instantánea sin lock de PAR-12. Si Backoffice cambia el máximo mientras tanto, la compra usa el valor anterior. Si el máximo bajó, la cuenta puede quedar por encima del tope nuevo, que es un estado válido (ver "Máximo reducido por Backoffice"). |
| `courseId` del evento frente a `courseCohortId` | Personas 1 y 6 | Se usa `courseId` como `courseCohortId`, igual que Persona 5 con `ITEM_CONFIRMED`. |
