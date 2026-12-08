# Coins — referencia del dominio de monedas

Describe cómo funciona hoy el dominio de monedas de Accounting: eventos contables, reversión, consultas, conciliación y pruebas.

- Todo sale del código de `develop`, no de documentos anteriores.
- No repite los payloads ni las tablas del modelo: remite a `docs/accounting-modelo.md` y al contrato `docs/contracts/accounting-service.asyncapi.yaml` (las secciones se nombran donde corresponde).
- Lo que no está confirmado con otro equipo se marca como **propuesta**.

## 1. Alcance

El dominio de monedas es dueño de:

- el ledger inmutable `coins_ledgers`;
- el crédito por desafío aprobado;
- el registro de los débitos que confirman un hold;
- la reversión administrativa;
- el historial paginado;
- la conciliación entre ledger y saldo.

No es dueño de:

- `StudentAccount` y su ciclo de vida;
- `coin_holds` y `reservedBalance`: los escribe el servicio de holds, que además descuenta el saldo antes de pedir el asiento;
- la liquidación de desafíos, que decide si hay crédito y cuánto: Accounting recibe el monto ya resuelto;
- el outbox, la idempotencia y el transporte Kafka.

Para el modelo completo ver `accounting-modelo.md`, secciones "2.b.a. MOVIMIENTOS DE MONEDAS" y "coins_ledgers".

## 2. Matriz de eventos contables

### 2.1. Asientos del ledger

Todo asiento se escribe con `LedgerWriteServiceImpl.recordEntry`: inserta el asiento, resuelve el `eventType` y escribe la fila de outbox en la misma transacción. El `eventType` se elige por `movementType` (`CoinLedgerEventType.resolveFrom`), nunca por el signo del monto.

| `movementType` | Operación que lo origina | Quién lo dispara | Signo de `amount` | Saldos que mueve | `eventType` | `sourceReferenceId` |
|---|---|---|---|---|---|---|
| `CHALLENGE_CREDIT` | Desafío aprobado: `CoinsCreditService.applyChallengeCredit` → `LedgerWriteService.post` | Motor de Desafíos, con `CHALLENGE_COMPLETED` por `challenges.events` (`ChallengeResolutionServiceImpl`, que delega en `ChallengeLiquidationFlow`) | Positivo | `totalBalance` sube. `reservedBalance` no cambia | `BALANCE_CREDITED` | `challengeId` (el `id_attempt` de Motor) |
| `CHALLENGE_BONUS_CREDIT` | La parte de las monedas de un desafío aprobado que vino de bonos (meta diaria, rachas), cuando Motor la informa en `resources.bonuses` (#585): `CoinsCreditService.applyChallengeCredit` con `bonusCoins` | Motor, con `CHALLENGE_COMPLETED` | Positivo | `totalBalance` sube. `reservedBalance` no cambia | `BALANCE_CREDITED` | `challengeId` (el mismo del `CHALLENGE_CREDIT`). Un solo asiento por cuenta e intento (`uq_coins_ledgers_challenge_bonus`), con la suma de todos los bonos. Si los bonos son todo el monto no hay `CHALLENGE_CREDIT`. La suma de los dos es siempre `resources.coins` |
| `CHEST_REWARD_CREDIT` | Victoria en el minijuego del cofre: `ChestRewardServiceImpl.credit` → `recordEntry` | Backend del cofre, con `POST .../chest-rewards`; hasta `app.coins.chest-reward.max-amount` por premio (100.000) | Positivo | `totalBalance` | `BALANCE_CREDITED` | `attempt_id` del cofre (único en toda la tabla: `uq_coins_ledgers_chest_reward`) |
| `DIRECT_PURCHASE_DEBIT` | Confirmación de un hold de compra directa: `HoldTransactionServiceImpl.confirmHold` → `appendDebitEntry` | Mercado, con `HOLD_CONFIRM_REQUESTED` por `accounting.events` (`HoldCommandsInboundHandler` → `HoldCommandProcessor`). Responde `HOLD_CONFIRMED` | Negativo | `totalBalance` y `reservedBalance` bajan lo mismo, antes de pedir el asiento. El ledger solo asienta | `BALANCE_DEBITED` | `orderId` del hold |
| `AUCTION_WIN_DEBIT` | Igual que el anterior, para un hold de subasta | Mercado, igual (`HOLD_CONFIRM_REQUESTED`) | Negativo | Igual que el anterior | `BALANCE_DEBITED` | `orderId` del hold |
| `AUCTION_LOSING_BID_DEBIT` | Igual que el anterior, para la oferta perdedora de una subasta donde pagan las perdedoras (`settlement = AUCTION_LOST`, #453) | Mercado, igual (`HOLD_CONFIRM_REQUESTED` con `settlement`) | Negativo | Igual que el anterior | `BALANCE_DEBITED` | `orderId` del hold |
| `COLLECTIVE_PURCHASE_DEBIT` | Cobro de una contribución de una meta colectiva que se cumplió (`settlement = GOAL_REACHED`): `HoldTransactionServiceImpl.chargeCollectiveContribution` → `appendDebitEntry`, una vez por hold del lote | Mercado, con `COLLECTIVE_PURCHASE_CONFIRM_REQUESTED` por `accounting.events` (`CollectiveChargeInboundHandler` → `CollectiveChargeProcessor`). Responde `COLLECTIVE_PURCHASE_CONFIRMED`. Detrás de `app.holds.collective.enabled` (prendido) | Negativo | Igual que el anterior | `BALANCE_DEBITED` | `orderId` del hold (el `goal_ref` de la meta) |
| `COLLECTIVE_FORFEIT_DEBIT` | Igual que el anterior, cuando la meta falló y el profesor configuró que las monedas se pierden (`settlement = GOAL_FORFEITED`) | Mercado, igual (`COLLECTIVE_PURCHASE_CONFIRM_REQUESTED`) | Negativo | Igual que el anterior | `BALANCE_DEBITED` | `orderId` del hold (el `goal_ref` de la meta) |
| `CASINO_BUY_IN_DEBIT` | Heredado: el casino de Mercado se retiró y ya no se asienta (sección 15). Se conserva para leer asientos históricos | - | Negativo | Igual que `DIRECT_PURCHASE_DEBIT` | `BALANCE_DEBITED` | `orderId` del hold |
| `CASINO_PAYOUT_CREDIT` | Heredado: el casino de Mercado se retiró y ya no se asienta (sección 15). Se conserva para leer asientos históricos | - | Positivo | `totalBalance` | `BALANCE_CREDITED` | `session_id` de Mercado |
| `CHALLENGE_ADJUSTMENT_CREDIT` | La nota de un intento ya liquidado se rectificó, el veredicto cambió y el intento vale más monedas que las ya acreditadas: `ChallengeAdjustmentServiceImpl.applyAdjustment` → `recordEntry` | Motor, con `CHALLENGE_RESULT_RECTIFIED` (apagado por defecto, ver 4.b.b.g) | Positivo | `reversion_of_id` nulo. No es una reversión y no toca `uq_coins_ledgers_challenge_credit`. Guarda la revisión de la rectificación en `result_revision` (#456) | `BALANCE_CREDITED` | `id_attempt` de Motor |
| `CHALLENGE_ADJUSTMENT_DEBIT` | Igual que el anterior, cuando el intento vale menos. Puede dejar `totalBalance` negativo, salvo que quede por debajo de `reservedBalance` (`ADJUSTMENT_BLOCKED_BY_PENDING_HOLDS`) | Motor, igual | Negativo | Igual que el anterior | `BALANCE_DEBITED` | `id_attempt` de Motor |
| `MANUAL_GRANT_CREDIT` | Premio decidido por una persona: `CoinGrantWriter` → `recordEntry` | Profesor o admin, con `POST .../coin-grants` | Positivo | `totalBalance` | `BALANCE_CREDITED` | `grant_id` (único por cuenta: `uq_coins_ledgers_manual_grant`) |
| `MANUAL_GRANT_DEBIT` | Igual, para quitar monedas. Apagado con `app.coins.grant.debit-enabled`. Nunca toca lo reservado ni deja el saldo negativo | Igual | Negativo | `totalBalance` | `BALANCE_DEBITED` | `grant_id`, igual |
| `COINS_REVERSAL` | Reversión de un asiento: `LedgerReversalServiceImpl.reverseTransaction` → `LedgerWriteService.post`; la de un intento con varios asientos, `postReversal` (un solo movimiento del saldo, por el neto) | Backoffice, con `COIN_LEDGER_REVERSAL_REQUESTED` por `accounting.events` (apagado); solo ADMIN. También la reversión de un intento ya liquidado (`CHALLENGE_REVERSED` de Motor, `reverseChallengeTransactions`), que además acepta a un `PROFESSOR` | Opuesto al del asiento original (`-original.amount`) | `totalBalance` suma la compensación. `reservedBalance` solo se lee | `MOVEMENT_REVERSED` | El del asiento original |

Notas:

- `appendDebitEntry` nunca descuenta saldo ni reservas. Si el saldo ya descontado quedó negativo, lanza `NegativeBalanceDebitException` y la confirmación completa se revierte.
- Revertir un débito da `amount > 0` y aun así sale `MOVEMENT_REVERSED`, porque el evento depende del `movementType`.
- El tipo de débito sale del tipo de orden del hold: `DIRECT_PURCHASE` → `DIRECT_PURCHASE_DEBIT`, `AUCTION_BID` → `AUCTION_WIN_DEBIT`, salvo que el confirm traiga `settlement = AUCTION_LOST` (la oferta perdedora de una subasta `losing_bids_pay` de Mercado, #453), que da `AUCTION_LOSING_BID_DEBIT`. `AUCTION_WON` o sin `settlement` es `AUCTION_WIN_DEBIT`; un valor que no es exacto es `MALFORMED_COMMAND` y un `settlement` sobre un hold que no es de subasta, `INVALID_ORDER_TYPE`. Los dos débitos colectivos no salen del tipo de orden, porque las dos formas de cerrar una meta comparten `COLLECTIVE_PURCHASE`: los decide el `settlement` del lote (`CollectiveSettlement.toDebitType()`), y `confirmHold` rechaza un hold colectivo con `INVALID_ORDER_TYPE`.
- El asiento de reversión guarda `reversion_of_id`, `performed_by_actor_id` y `performed_by_actor_role`. Los asientos ordinarios los dejan en NULL.

### 2.2. Qué sale al outbox en un asiento

Es igual para los cuatro tipos.

| Campo del outbox | Valor |
|---|---|
| `aggregateType` | `COINS_LEDGER` |
| `aggregateId` | id de la cuenta (`StudentAccount`) |
| `partitionKey` (key del mensaje) | `studentId:courseId` |
| `eventId` | UUID nuevo por cada asiento. No es el `sourceReferenceId` |
| Tópico | `accounting.events` (lo resuelve `AggregateTopicResolver`) |
| Payload | `CoinLedgerEventPayload`: `accountId`, `studentId`, `courseId`, `ledgerEntryId`, `amount`, `totalBalance` (saldo posterior al asiento), `movementType`, `sourceReferenceId`, `description`, `createdDatetime` |

- En `COINS_REVERSAL` la `description` se publica en `null`: el motivo es texto libre, puede traer datos personales y queda solo en el asiento como pista de auditoría.
- **Pendiente:** revisar si el campo `description` se puede sacar de la firma del evento (ver sección 7).
- El contrato de cada mensaje está en el AsyncAPI: operación `publishCoinLedgerEvents`.
- El débito de una compra tiene pruebas de punta a punta: por Kafka (`HoldCommandsKafkaIntegrationTest`, de Nacho) y, del lado del ledger, el asiento, el `BALANCE_DEBITED` completo, la cadena de saldos y la atomicidad (`CoinsPurchaseDebitMySqlIntegrationTest` y `CoinsPurchaseDebitAtomicityMySqlIntegrationTest`).

### 2.3. Eventos que no nacen de un asiento

| `eventType` | Cuándo sale | `aggregateType` / `aggregateId` | Key | Estado |
|---|---|---|---|---|
| `COIN_LEDGER_REVERSAL_COMPLETED` | Una reversión se aplicó. Contesta al pedido `COIN_LEDGER_REVERSAL_REQUESTED` | `COINS_LEDGER` / id de la cuenta | `studentId:courseId` | **Propuesta**: el nombre y el payload no están confirmados con Backoffice ni con Notifications. En el AsyncAPI figura `handler-only` |
| `COIN_LEDGER_REVERSAL_REJECTED` | Una reversión se rechazó por una regla de negocio | `COINS_LEDGER` / id de la cuenta | `studentId:courseId` | **Propuesta**, igual que el anterior |
| `LIQUIDATION_REJECTED` con motivo `INVALID_COINS_AWARDED` | Un desafío aprobado llega con monto de monedas nulo, ausente o negativo; no aplica a un LLM aprobado, que nunca acredita y se liquida igual (desde 2026-10-13), ni a un `NORMAL` aprobado con `0` exacto, que se liquida sin acreditar (desde 2026-10-15) | `CHALLENGE` / `challengeId` | `studentId:courseId` | El motivo está acordado con el equipo. Motor consume `LIQUIDATION_REJECTED` y guarda `reason` (hasta 64 caracteres) |
| `LIQUIDATION_REJECTED` con motivo `ATTEMPT_ALREADY_SETTLED` | Un segundo cierre (`CHALLENGE_COMPLETED` o `CHALLENGE_ABORTED`) de un intento que ya se liquidó en esa cuenta, con otro `eventId`. Desde 2026-10-14 lo decide `challenge_settlements`; la guarda de monedas queda como segunda defensa | `CHALLENGE` / `challengeId` | `studentId:courseId` | **Propuesta** de Accounting. Motor la cubre también para desaprobados y la guarda como rechazo con ese `reason` (tpi-engine-challenge#123) |

Notas:

- En las dos respuestas de reversión, si el asiento pedido no existe no hay cuenta: `aggregateId` y key son el id del asiento.
- Ambas respuestas llevan `correlationId` = `eventId` del pedido y un `eventId` propio. El detalle de la reversión está en la sección 3.
- `LIQUIDATION_REJECTED` se publica en una transacción nueva (`REQUIRES_NEW`), después de revertir el intento. Su `correlationId` es el `eventId` del `CHALLENGE_COMPLETED` rechazado.
- Un monto ausente o `null` en `resources.coins` llega como `null` y termina en el mismo rechazo, salvo en un LLM aprobado, que se liquida sin acreditar. Un `0` exacto en un `NORMAL` aprobado no se rechaza: se liquida sin acreditar, como el LLM (desde 2026-10-15).
- **Un `CHALLENGE_CREDIT` por intento y por cuenta.** La idempotencia del mensaje es por `eventId`, así que un reenvío del mismo intento con otro `eventId` (el que se acordó con Motor para reparar un rechazo) no lo frena. Desde 2026-10-14 lo frena primero el registro de cierres `challenge_settlements` (ver `accounting-modelo.md`, "Duplicados" en 4.b.b.c.b): un segundo cierre del intento se rechaza antes de llegar a las monedas, con `ATTEMPT_ALREADY_SETTLED` o, si el primero fue una anulación, con `ATTEMPT_ALREADY_ABORTED`. Debajo quedan dos defensas propias de monedas:
  - Guarda: `CoinsCreditServiceImpl.applyChallengeCredit`, con la cuenta ya bloqueada y antes de tocar el saldo, consulta `CoinsLedgerRepository.existsChallengeCredit(accountId, challengeId)`. Si da `true`, lanza `ChallengeCreditAlreadyAppliedException`, y el orquestador publica `LIQUIDATION_REJECTED` con `ATTEMPT_ALREADY_SETTLED`. Primero el lock y después la consulta, para que dos eventos simultáneos no pasen los dos.
  - Índice: `uq_coins_ledgers_challenge_credit` (`V20261006120000`), único y funcional sobre (`account_id`, `source_reference_id`) solo para `CHALLENGE_CREDIT`. Las reversiones, que comparten referencia con su original, y los otros tipos de movimiento no chocan. El espejo H2 no lo tiene: solo se prueba en MySQL.
  - Un desaprobado o un LLM aprobado no pasan por estas dos defensas porque no acreditan; su cierre repetido lo rechaza `challenge_settlements`.
- Los otros motivos de `LIQUIDATION_REJECTED` no son de monedas y no se describen acá.

### 2.4. Qué hay que prender para que corra cada flujo

| Flujo | Propiedades |
|---|---|
| Escribir asientos (`recordEntry`) | `app.coins.writer.enabled=true` (hoy `true`) |
| Reversión: pedido y respuesta | `app.coins.reversal-handler.enabled=true` (hoy `false`: apagado hasta que haya un requisito del PRD, issue #136) y `accounting.messaging.consumers-enabled=true`. Sin la primera, un `COIN_LEDGER_REVERSAL_REQUESTED` va al DLT con `HANDLER_DISABLED` (MSG-06); sin la segunda no llega ningún pedido (ver la tabla de abajo) |
| Débitos por confirmación de hold | `app.holds.commands.enabled=true` (hoy `true`) y `accounting.messaging.consumers-enabled=true`. Prende los cinco comandos de Mercado; solo la compra directa está probada de punta a punta y es la única que usa Mercado |

Estado por entorno:

| Flujo | En el repo (`spring-boot:run` local con el perfil `dev`, y tests) | En la plataforma (`.tpi/platform/docker-compose.yml`) |
|---|---|---|
| Reversión de Backoffice | **Apagado**: `consumers-enabled` vale `false` por defecto (`KAFKA_CONSUMERS_ENABLED`), para que nadie consuma del bus compartido desde su máquina. No llega ningún pedido | **Apagado**: el compose pone `KAFKA_CONSUMERS_ENABLED=true`, pero `app.coins.reversal-handler.enabled=false` por defecto (issue #136), así que un `COIN_LEDGER_REVERSAL_REQUESTED` va al DLT con `rejected` `HANDLER_DISABLED` (MSG-06), sin respuesta. Backoffice ya no lo manda. Para prenderlo hay que poner el flag en `true` |
| Débitos por confirmación de hold | **Apagado**: `app.holds.commands.enabled` ya vale `true`, pero `consumers-enabled` vale `false` por defecto, así que no llega ningún comando | **Prendido**: con `KAFKA_CONSUMERS_ENABLED=true`, un `HOLD_CONFIRM_REQUESTED` de Mercado confirma el hold y asienta el débito (`DIRECT_PURCHASE_DEBIT`) |

> **Nota:** `consumers-enabled` es el listener común de `accounting.events`, `market.events` y `challenges.events`: apagarlo o prenderlo afecta a los tres tópicos, no solo a la reversión. Los comandos de holds se prendieron en la #120 (N1.1) para la compra directa; las subastas (`AUCTION_WIN_DEBIT`) llegan en el sprint 3, cuando Mercado las implemente.

## 3. Reglas de reversión

Una reversión es un asiento compensatorio por el total del original. No existe la reversión parcial, y el asiento original nunca se modifica ni se marca.

Contrato del pedido y de las respuestas: AsyncAPI, operaciones `receiveCoinReversalRequest` y `publishCoinReversalReplies`. Modelo: `accounting-modelo.md`, sección `LedgerReversalService`.

### 3.1. Reglas

| Regla | Qué hace el código |
|---|---|
| Solo ADMIN en el pedido directo | `reverseTransaction` rechaza si `actorId` es nulo o `actorRole != ADMIN`: un `PROFESSOR` es un valor de `ActorRole` (existe para la reversión de un intento liquidado) pero por este camino también se rechaza como `NOT_AUTHORIZED`. Un rol ausente o desconocido también. La reversión de un intento ya liquidado usa `reverseChallengeTransactions`, que acepta `ADMIN` y `PROFESSOR` y comparte todas las demás reglas. No hay endpoint HTTP de reversión: el pedido llega solo por `accounting.events`. |
| Asiento compensatorio | `amount = -original.amount`, siempre calculado desde el asiento guardado. `expectedAmount` nunca se usa para calcularlo. |
| Trazabilidad | El asiento nuevo es `COINS_REVERSAL`, con `reversion_of_id` = id del original, el mismo `sourceReferenceId` y los datos del ADMIN (`performed_by_actor_id` y `performed_by_actor_role`). El motivo queda en `description`. |
| Una sola reversión por asiento | Chequeo previo con lock, respaldado por `UNIQUE(reversion_of_id)` en la base. Ante una colisión de concurrencia, el repositorio devuelve `DataIntegrityViolationException`, que es un fallo técnico: el intento se revierte y la reentrega se rechaza como `ALREADY_REVERSED` desde el chequeo previo. |
| No se revierte una reversión | Rechazo explícito si el original es `COINS_REVERSAL`. |
| Cuenta activa | Si la cuenta del original está inactiva, se rechaza. No se la reactiva ni se da permiso especial por ser ADMIN. |
| Motivo obligatorio | No vacío y de hasta 100 caracteres (largo de la columna `description`). Se valida antes de escribir. |
| `expectedAmount` | Es una **magnitud**. Se compara contra `original.amount.abs()`. Si no coincide, se rechaza. **Pendiente:** el servicio acepta `null` y se saltea la comparación, aunque el pedido que llega por Kafka siempre lo trae (ver sección 7). |
| Saldo negativo permitido | El saldo resultante puede quedar por debajo de cero. No se lo normaliza ni se genera otra compensación para taparlo. |
| Holds pendientes | Si `totalBalance + compensación < reservedBalance`, se rechaza con `REVERSAL_BLOCKED_BY_PENDING_HOLDS`. No se escribe asiento, no se toca el saldo ni los holds. El ADMIN vuelve a pedirla cuando los holds se resuelvan. |
| Orden de escritura | Se inserta primero el asiento con el `balanceAfter` ya calculado y después se aplica el saldo. Una falla del insert nunca deja el saldo modificado. |
| Qué no hace | No libera holds, no resta reservas, no devuelve ítems ni borra una compra. |

Orden de las validaciones en `reverseTransaction`:

1. Actor autorizado.
2. El original existe.
3. No es una reversión.
4. La cuenta está activa (con la cuenta ya bloqueada).
5. No tiene reversión previa.
6. Motivo válido.
7. `expectedAmount` coincide.
8. Los holds pendientes siguen cubiertos.

### 3.2. Pedido, respuesta y reenvío

El pedido es `COIN_LEDGER_REVERSAL_REQUESTED`, que llega por `accounting.events` (`CoinReversalInboundHandler`) y lo ejecuta `CoinReversalRequestHandlerImpl`. Ese handler está apagado por defecto (`app.coins.reversal-handler.enabled=false`, issue #136) hasta que haya un requisito del PRD.

**Qué se contesta.** Siempre una respuesta a Backoffice, con `correlationId` = `eventId` del pedido (los destinos están en la sección 2.3):

- `COIN_LEDGER_REVERSAL_COMPLETED`, con los ids del asiento original y del compensatorio, `studentId`, `courseId`, el monto con signo y el `totalBalance` resultante.
- `COIN_LEDGER_REVERSAL_REJECTED`, con `ledgerEntryId`, `reason` y `message`.

**Dos transacciones independientes.**

1. **Intento:** registra la idempotencia, ejecuta la reversión, escribe la respuesta en el outbox y la guarda como `result_payload`, todo junto. Si hay un rechazo de negocio, esta transacción se revierte entera: saldo, asiento e idempotencia.
2. **Rechazo:** en una transacción nueva se vuelve a registrar el pedido y se escribe `COIN_LEDGER_REVERSAL_REJECTED`. Si otra entrega ya lo resolvió, se reenvía la respuesta guardada.

**Reenvío.** Un pedido con un `eventId` ya registrado no vuelve a ejecutar nada. Reenvía la respuesta guardada con el mismo `eventId`, mediante `OutboxEventPort.resend`, y el receptor deduplica por ese id. Dos casos borde:

- Si la respuesta guardada tiene el formato anterior a la publicación, no se reenvía y queda una línea WARN.
- Si está incompleta o ilegible, es un fallo técnico con un mensaje claro.

**Llamar sin transacción.** `handle` abre sus propias transacciones: si lo llaman con una abierta, falla de inmediato con `IllegalTransactionStateException`.

**Auditoría.** Cada reversión aplicada o rechazada deja una línea con el actor, el asiento y el motivo codificado. La descripción libre no se loguea. La línea del rechazo se escribe después del commit y solo si la respuesta se guardó.

**Estado en el contrato.** Los nombres `COIN_LEDGER_REVERSAL_COMPLETED` y `COIN_LEDGER_REVERSAL_REJECTED` y la forma del payload son una **propuesta**: faltan confirmarlos con Backoffice y con Notifications. En el AsyncAPI figuran `handler-only`, porque no hay prueba contra un broker real.

### 3.3. Motivos de rechazo y qué política cubre cada uno

El `message` es un texto fijo por motivo (`CoinLedgerReversalRejectionReason`): no lleva ids, montos ni datos del pedido. El dato para decidir es el `reason`.

| `reason` | Excepción | Qué política cubre | `message` |
|---|---|---|---|
| `LEDGER_ENTRY_NOT_FOUND` | `LedgerEntryNotFoundException` | El asiento a revertir no existe | The ledger entry does not exist. |
| `ALREADY_REVERSED` | `DuplicateReversalException` | Un original admite una sola compensación, también con dos pedidos distintos a la vez | The ledger entry was already reversed. |
| `REVERSAL_OF_REVERSAL_NOT_ALLOWED` | `ReversalOfReversalNotAllowedException` | No se revierte una reversión: sin cadenas de compensaciones | A reversal entry cannot be reversed. |
| `INVALID_REASON` | `InvalidReversalReasonException` | Motivo obligatorio, no vacío y de hasta 100 caracteres | The reversal needs a non-blank description of at most 100 characters. |
| `EXPECTED_AMOUNT_MISMATCH` | `ExpectedAmountMismatchException` | `expectedAmount` es una magnitud y debe coincidir con la del original | The expected amount does not match the amount of the ledger entry. |
| `NOT_AUTHORIZED` | `UnauthorizedReversalActorException` | Solo ADMIN, y un rol escrito en el JSON no alcanza por sí solo | Only an ADMIN can request a coins reversal. |
| `ACCOUNT_STATE_NOT_ALLOWED` | `AccountInactiveException` | Cuenta inactiva: no hay corrección administrativa | The account of the ledger entry is not active. |
| `REVERSAL_BLOCKED_BY_PENDING_HOLDS` | `ReversalBlockedByPendingHoldsException` | El saldo resultante quedaría por debajo de lo reservado por holds pendientes | The reversal would leave the balance below the amount reserved by pending holds. |

Los ocho son todos los valores del enum. Cualquier otra excepción es un fallo técnico, no un rechazo.

Otras políticas que **no** producen un motivo de rechazo:

| Política | Qué pasa | Estado |
|---|---|---|
| Crédito posterior a una deuda | El crédito por desafío nunca se bloquea por un saldo negativo: simplemente suma (`-80 + 30 = -50`). | Resuelto por ausencia de validación. Falta que el contrato del proyecto lo confirme |
| Reversión de un crédito "ya consumido" | No hay evidencia contable que relacione un gasto con un crédito, así que no se rechaza: la reversión se aplica y puede dejar deuda. No se inventa un FIFO ni una tabla de asignación. | **Pendiente**: sin criterio acordado con el equipo ni con la cátedra |

### 3.4. Cuándo NO se contesta

En estos casos no sale ninguna respuesta a Backoffice:

| Caso | Qué pasa |
|---|---|
| Pedido mal formado: `ledgerEntryId` o `actorId` ausente o que no es un UUID, o `expectedAmount` que no es un número | `MalformedInboundEventException`: va directo a `accounting.events.DLT`, sin reintentos y sin tocar la base. |
| Fallo técnico (base caída, colisión de concurrencia, excepción no mapeada) | La transacción se revierte, incluida la idempotencia. Se reintenta 3 veces con espera fija de 2000 ms (si falla Cursos, con espera creciente hasta un minuto) y después va al DLT. |

Un pedido mal formado no se contesta porque la respuesta necesita el id del asiento y, a veces, la cuenta. El DLT no le avisa a Backoffice.

Un pedido con el JSON bien formado, pero con un rol desconocido o un motivo inválido, **sí** se contesta, con `NOT_AUTHORIZED` o `INVALID_REASON`.

## 4. Política de consultas (historial de monedas)

Dos endpoints de lectura sobre `coins_ledgers`, en `CoinsHistoryController`. Solo leen: no hay endpoint HTTP que escriba monedas. Modelo: `accounting-modelo.md`, endpoints `.../coins-movements`.

Los controllers solo existen con `app.coins.history.enabled=true` (hoy `true`).

### 4.1. Endpoints y roles

La ruta base es `${app.api.private-path}/courses/{courseId}/accounts`.

| Ruta | Rol | Qué devuelve |
|---|---|---|
| `GET /me/coins-movements` | `STUDENT` | Los movimientos de la cuenta del propio alumno en ese curso |
| `GET /{studentId}/coins-movements` | `ADMIN` | Los movimientos de ese alumno en ese curso |

- **Roles.** El Gateway envía `ALUMNO` y el filtro de identidad lo traduce a `STUDENT`. `PROFESOR` (`PROFESSOR`) no tiene acceso a ninguno de los dos: recibe 403. Un ADMIN tampoco puede usar `/me`.
- **Regla `/me`.** El `studentId` sale de la identidad que armó el filtro a partir de `X-User-Id`. Nunca es un parámetro ni parte de la URL, así que un alumno no puede pedir la cuenta de otro.
- **Alcance por curso.** Las dos rutas filtran por `studentId` y `courseId`: no mezclan cursos.
- **Auditoría.** La consulta de un ADMIN deja una línea `COINS_HISTORY_QUERY` en el logger `accounting.audit`, con el ADMIN, la cuenta, el alumno, el curso, la página y la ventana. Se escribe con `AuditLogger`, con la página ya leída (`result=SUCCESS`): una consulta que falla por un error técnico no deja línea de auditoría. La consulta `/me` no se audita.

### 4.2. Parámetros

| Parámetro | Tipo | Por defecto | Regla |
|---|---|---|---|
| `page` | entero | `0` | Base cero. No puede ser negativo |
| `size` | entero | `20` | Mínimo `1`, máximo `100` |
| `from` | fecha y hora ISO-8601 con zona | sin límite | Inclusivo: `created_datetime >= from` |
| `to` | fecha y hora ISO-8601 con zona | sin límite | Exclusivo: `created_datetime < to` |

- **Formato de `from` y `to`.** ISO-8601 con zona o desplazamiento, por ejemplo `2026-10-01T00:00:00-03:00` o `2026-10-01T03:00:00Z`. Un valor que no es una fecha se rechaza con 400.
- **Zona horaria.** El servicio convierte `from` y `to` a un instante (UTC) y compara contra `created_datetime`, que se guarda como instante. La zona que mande el cliente solo decide qué momento es, no cambia el resultado.
- **Fechas de la respuesta.** `createdDatetime` es un instante, que Jackson serializa en ISO-8601 (UTC). **Pendiente:** ningún test fija ese formato, ni el comportamiento ante una fecha sin zona (ver sección 7).
- **Ventana invertida o vacía.** Si `from >= to`, se rechaza. Si se manda solo uno de los dos, no hay nada contra qué compararlo.

### 4.3. Orden y paginación

- **Orden fijo:** `created_datetime DESC, id DESC`. Las más nuevas primero, y el `id` desempata de forma estable. El cliente no puede cambiarlo.
- **Paginación obligatoria.** Siempre se devuelve una página. No hay forma de pedir todo el historial de una vez.
- **Total.** `total_elements` cuenta todos los movimientos de la ventana, y `total_pages = ceil(total_elements / size)`, o `0` si no hay ninguno. Una página más allá de la última devuelve `content` vacío con el total correcto.

### 4.4. Respuesta

Un objeto `LedgerHistoryPage`. Los nombres son las claves del JSON, en snake_case; en Java son los mismos en camelCase:

| Campo | Contenido |
|---|---|
| `content` | Lista de movimientos |
| `page`, `size` | Los pedidos |
| `total_elements`, `total_pages` | Totales de la ventana |

Cada movimiento (`LedgerEntryView`):

| Campo | Contenido |
|---|---|
| `id` | Id del asiento |
| `amount` | Monto con signo |
| `balance_after` | Saldo de la cuenta justo después del asiento |
| `movement_type` | Uno de los cuatro tipos de la sección 2 |
| `source_reference_id` | Referencia de negocio (la reversión conserva la del original) |
| `description` | Nota o motivo. Nula en el crédito por desafío. En `/me`, nula también en `COINS_REVERSAL`: el motivo de una reversión es texto libre que puede traer datos personales, igual que en el evento (2.2); la ruta `/{studentId}` (ADMIN) lo trae completo. El motivo de una asignación manual se ve en las dos (sección 12) |
| `created_datetime` | Instante en que se persistió |
| `reversion_of_id` | En una reversión, el asiento original. Si no, `null` |
| `reversed_by_entry_id` | Si el asiento fue revertido, la reversión que lo compensa. Si no, `null` |

`reversed_by_entry_id` sale de un `LEFT JOIN` del ledger consigo mismo, dentro de la misma consulta: no hay una consulta extra por fila.

### 4.5. Cuenta inexistente y errores

- **Cuenta sin movimientos (en la ventana pedida):** devuelve una página vacía (`content` vacío, totales en `0`).
- **Cuenta inexistente (decisión 2026-10-28):** es un error, nunca una página vacía, con el mismo criterio que el resto de las consultas por alumno. En `/me` es `404` `ACCOUNTING_ACCOUNT_PROVISIONING`, igual que `GET /accounts/me`: el alumno puede estar matriculado y la cuenta todavía no creada. En `/{studentId}` (ADMIN) es `404` `ACCOUNTING_ACCOUNT_NOT_FOUND`, y la línea `COINS_HISTORY_QUERY` queda `REJECTED` con `reason=ACCOUNT_NOT_FOUND`: un `studentId` mal escrito ya no se ve igual que un alumno sin movimientos.
- **Falla de la base:** es un error, no una página vacía.

| Código | `errorCode` | Cuándo |
|---|---|---|
| 400 | `INVALID_QUERY` | `page` negativo, `size` fuera de `1..100`, o ventana invertida o vacía |
| 400 | `INVALID_PARAMETER` | Un parámetro que no se puede convertir, por ejemplo una fecha mal formada |
| 401 | — | Pedido sin identidad válida |
| 403 | `ACCESS_FORBIDDEN` | Rol que no corresponde al endpoint, o falta la identidad verificada al resolver la regla de negocio |

## 5. Conciliación

La conciliación verifica que el saldo guardado de cada cuenta coincida con lo que dice el ledger. Solo diagnostica: nunca corrige. Una corrección real sigue siendo una reversión (`COINS_REVERSAL`) pedida por un ADMIN (sección 3). Modelo: `accounting-modelo.md`, sección "sincronización del ledger".

### 5.1. Qué compara

`BalanceReconciliationServiceImpl.reconcileAccount` compara, para una cuenta:

| Valor | De dónde sale |
|---|---|
| `observedBalance` | `totalBalance` guardado en `student_accounts` |
| `reconstructedBalance` | La suma de `amount` de todos los asientos de esa cuenta en `coins_ledgers` (`0` si no hay ninguno) |
| `difference` | `observedBalance - reconstructedBalance` |

La cuenta es consistente si `difference` es cero.

- La suma incluye los asientos de reversión: cada compensación ya viene con signo.
- No compara `reservedBalance` contra los holds pendientes, ni recorre la cadena de `balanceAfter`. Esa verificación de reservas es del dominio de holds.
- Incluye cuentas activas e inactivas.

### 5.2. Cómo se evita leer un estado a medias

- **Primero, el lote sin lock (#528).** `reconcileCohort` y `reconcileAll` leen cada lote en dos consultas, sin bloquear ninguna cuenta: los saldos guardados (`CoinsAccountPort.findBalanceSnapshots`, que usa la misma lectura que la conciliación de vidas) y la suma del ledger de todas las cuentas del lote (`CoinsLedgerRepository.sumAmountByAccounts`, agrupada por cuenta). Una cuenta que cuadra en esa lectura queda como consistente, sin lock.
- **Lo que no cuadra se confirma con lock.** Una cuenta que no cuadra en el lote, o que no aparece en esa lectura, se vuelve a conciliar con `reconcileAccount`. Solo ese camino deja el WARN, así que una escritura que cae entre las dos lecturas del lote nunca termina en una alerta falsa. Si falla la lectura del lote, el lote entero sigue cuenta por cuenta, como antes.
- **Límite conocido (el mismo que vidas).** Las dos lecturas del lote no son el mismo instante. Una cuenta descuadrada por X que recibe justo entre las dos un movimiento de exactamente X se ve consistente en esa corrida; la siguiente la vuelve a revisar.
- **Lock primero, en `reconcileAccount`.** Bloquea la cuenta (`SELECT ... FOR UPDATE`) y recién después suma el ledger. Así cualquier escritura en vuelo termina y confirma antes de comparar, y los dos valores salen del mismo punto consistente.
- **Una transacción corta por cuenta.** Cada cuenta que se confirma con lock se concilia en su propia transacción, con `TransactionTemplate` explícito (no `@Transactional`, porque una llamada interna entre métodos de la misma clase se saltearía el proxy). Nunca se mantiene un lock sobre un lote.
- **`READ COMMITTED`.** La lectura del lote y la de cada cuenta. La lectura de la cuenta previa al `FOR UPDATE` no fija una foto del ledger mientras espera el lock. Con el lock tomado, nadie confirma asientos de esa cuenta.

### 5.3. Tres formas de correrla

| Forma | Alcance | Resultado |
|---|---|---|
| `reconcileAccount(accountId)` | Una cuenta | `AccountReconciliationResult` |
| `reconcileCohort(courseId, batchSize)` | Todas las cuentas de un curso | `CohortReconciliationReport` |
| `reconcileAll(batchSize)` | Todas las cuentas de todos los cursos | `CoinsReconciliationRunSummary` |

- **Recorrido.** `reconcileCohort` y `reconcileAll` avanzan por cursor sobre el id de cuenta, en lotes de `batchSize`. `reconcileAll` no necesita la lista de cursos y nunca suma montos de cursos distintos: la suma del lote se agrupa por cuenta.
- **`batchSize`.** De 1 a 500. Fuera de ese rango se rechaza con `InvalidCoinsReconciliationRequestException` (400, `INVALID_QUERY`).
- **Un fallo no frena el lote.** Si una cuenta no se puede verificar, se registra como **inconclusa** y se sigue con las demás. Una cuenta inconclusa no es un descuadre.

Resultados:

| Objeto | Campos |
|---|---|
| `AccountReconciliationResult` | `accountId`, `studentId`, `courseCohortId`, `observedBalance`, `reconstructedBalance`, `difference`, `checkedAt` |
| `AccountReconciliationFailure` | `accountId`, `reason` |
| `CohortReconciliationReport` | `courseCohortId`, `results`, `failures`, `checkedAt` |
| `CoinsReconciliationRunSummary` | `checkedAccounts`, `consistentAccounts`, `discrepancyAccounts`, `inconclusiveAccounts`, `flaggedAccountIds`, `startedAt`, `finishedAt` |

### 5.4. Reporte por curso (endpoint ADMIN)

`GET ${app.api.private-path}/courses/{courseId}/coins-reconciliation?batchSize=200`

- Rol `ADMIN`. Devuelve el `CohortReconciliationReport` de ese curso, con una fila por cuenta y la lista de las que no se pudieron verificar.
- Es de solo lectura y usa el mismo servicio que el job.
- **Auditoría.** Llama a `requestCohortReport`, que delega en `reconcileCohort` y, con el reporte ya armado, deja una línea `COINS_RECONCILIATION_REQUESTED` (actor: el ADMIN; `reference`: el curso; detalles `courseId`, `batchSize`, `reviewed`, `mismatched`, `inconclusive`, sin ids de alumno ni de cuenta ni montos). Un 403, un `batchSize` inválido o una falla del reporte no dejan línea. `reconcileCohort` y el job no auditan. Formato: `docs/observability/audit.md`.
- Existe solo con `app.coins.reconciliation.enabled=true`.

### 5.5. El job programado

`CoinsReconciliationJob` recorre todas las cuentas con `reconcileAll`, fuera de los picos de uso.

| Aspecto | Valor |
|---|---|
| Horario | `app.coins.reconciliation.cron`, por defecto `0 0 4 * * *`: todos los días a las 04:00 UTC |
| Lote | `app.coins.reconciliation.batch-size`, por defecto `200` (de 1 a 500) |
| Solapamiento | El job de vidas corre a las 04:30 UTC, media hora después, para que no se pisen |
| Trazabilidad | Como no hay un pedido HTTP, la corrida fija su propio `requestId` (`coins-reconciliation-<uuid>`) en el log, para agrupar sus líneas |
| Resumen | Al terminar escribe una línea INFO con las cuentas revisadas, consistentes, con descuadre e inconclusas |
| Duración | No tiene un timeout global: cada cuenta se revisa en su propia transacción corta, y un fallo de lectura no corta el lote. Para vigilar una corrida larga, la métrica `duration` (sección 5.7) |

### 5.6. Qué deja en el log

Todas las líneas son WARN y se buscan por la etiqueta.

| Etiqueta | Cuándo | Contenido |
|---|---|---|
| `COINS_RECONCILIATION_DISCREPANCY` | La cuenta tiene un descuadre | `account`, `student`, `course`, saldo observado, saldo reconstruido y `difference` |
| `COINS_RECONCILIATION_INCONCLUSIVE` | No se pudo leer la cuenta | `account` y el motivo de la falla |

Nunca se corrige nada: ni el saldo ni el ledger.

### 5.7. Métricas

Salen por `/actuator/prometheus` (puerto de management, `8091`) y siguen la convención de la plataforma: nombres `accounting.coins.reconciliation.*` y tags de pocos valores, nunca un id de cuenta ni de alumno. El código está en `CoinsReconciliationMetrics`, y `CoinsReconciliationMetricsTest` fija los nombres (escritos como literales en los asserts) y los tags.

| Métrica (Micrometer) | Nombre en Prometheus | Tags | Qué mide |
|---|---|---|---|
| `accounting.coins.reconciliation.runs` | `accounting_coins_reconciliation_runs_total` | `result=completed\|failed` | Corridas del job: terminó o cortó con una excepción |
| `accounting.coins.reconciliation.accounts` | `accounting_coins_reconciliation_accounts_total` | `result=consistent\|inconclusive` | Cuentas revisadas: las que cuadran y las que no se pudieron leer |
| `accounting.coins.reconciliation.discrepancies` | `accounting_coins_reconciliation_discrepancies_total` | — | Cuentas con descuadre (la misma condición de `COINS_RECONCILIATION_DISCREPANCY`). Es el insumo de F1.4 |
| `accounting.coins.reconciliation.duration` | `accounting_coins_reconciliation_duration_seconds_count`, `_sum` y `_max` | — | Duración de cada corrida terminada |
| `accounting.coins.reconciliation.last.run` | `accounting_coins_reconciliation_last_run_seconds` | — | Segundos desde epoch en que terminó la última corrida, sea cual sea su resultado; `0` si no hubo ninguna |

- **Solo cuentan las corridas del job.** El reporte ADMIN por curso (`GET .../coins-reconciliation`) no suma a estas métricas.
- Las métricas son contadores acumulados desde que arranca el proceso: en Prometheus se consultan con `increase(...)` o `rate(...)`.
- Para alertar que el job se frenó: `accounting_coins_reconciliation_last_run_seconds > 0 and time() - accounting_coins_reconciliation_last_run_seconds > 129600` (36 horas). La guarda `> 0` es necesaria: el gauge arranca en `0` y sigue así hasta la primera corrida después de cada reinicio (puede ser casi un día), y para siempre si el job está apagado en ese entorno. Con esa guarda, un job apagado no alerta; si hace falta detectarlo, se alerta por separado con `absent(accounting_coins_reconciliation_runs_total)`.

### 5.8. Métricas de crédito, débito y reversión

Salen por `/actuator/prometheus` (puerto de management, `8091`) y siguen la convención de la plataforma: nombres `accounting.<dominio>.<cosa>` y tags de pocos valores, en minúsculas. Nunca llevan `studentId`, `accountId`, `eventId`, `ledgerEntryId` ni `challengeId`. Son parte de la §5 del plan del sprint 2 (lo específico de monedas). El código está en `CoinsCreditMetrics`, `CoinsDebitMetrics` y `CoinsReversalMetrics` (`services/impl/coins`); `CoinsCreditMetricsTest`, `CoinsDebitMetricsTest` y `CoinsReversalMetricsTest` fijan nombres y tags, que son el contrato con los paneles.

Prometheus agrega el sufijo `_total` a los contadores: `accounting.coins.credit` se consulta como `accounting_coins_credit_total`, `accounting.coins.debit` como `accounting_coins_debit_total` y `accounting.coins.reversal` como `accounting_coins_reversal_total`.

#### 5.8.1. `accounting.coins.credit`

Créditos de monedas por un desafío aprobado (`CoinsCreditServiceImpl.applyChallengeCredit`). Un LLM aprobado no llama a `applyChallengeCredit` con ningún monto, así que no cuenta ningún `result` (decisión 2026-10-13).

| Tag | Valores |
|---|---|
| `result` | `credited`, `rejected`, `already_settled` |

| `result` | Qué significa | Cuándo se cuenta |
|---|---|---|
| `credited` | El crédito se asentó en el ledger | **Después del commit.** El crédito corre dentro de la transacción de la liquidación: si después fallan las vidas o los ítems, todo se revierte y el mensaje se reintenta. Contarlo en el momento sumaría un crédito que nunca existió por cada reintento |
| `rejected` | El monto es `0`, negativo o ausente (`InvalidChallengeCreditAmountException`) | En el momento de rechazarlo: no se reintenta |
| `already_settled` | El intento ya había acreditado en esa cuenta y llega otro `CHALLENGE_COMPLETED` con otro `eventId` (`ChallengeCreditAlreadyAppliedException`, `LIQUIDATION_REJECTED` con `ATTEMPT_ALREADY_SETTLED`, ver sección 2.3) | En el momento: no se reintenta. No suma a `credited` |

- Las 3 series (una por `result`) se registran en 0 al arrancar, así que `increase()` ve el primer hecho de cada pod.
- Una cuenta inexistente o inactiva **no** cuenta acá: ese rechazo es de la liquidación (`LIQUIDATION_REJECTED` con `ACCOUNT_NOT_FOUND` o `ACCOUNT_INACTIVE`), no del crédito.
- Una cuenta que se acredita sin transacción abierta (solo pasa en pruebas) cuenta en el momento.

#### 5.8.2. `accounting.coins.debit`

Débitos de monedas confirmados (`LedgerWriteServiceImpl.appendDebitEntry`, al que llaman `confirmHold` y el cobro en lote de la meta colectiva). Cubre la compra directa, la subasta ganada y los dos débitos de la meta colectiva (cumplida o perdida). La subasta y la meta colectiva, cuando Mercado las implemente.

| Tag | Valores |
|---|---|
| `result` | `debited`, `rejected` |
| `movement_type` | `direct_purchase_debit`, `auction_win_debit`, `auction_losing_bid_debit`, `collective_purchase_debit`, `collective_forfeit_debit` |

| `result` | Qué significa | Cuándo se cuenta |
|---|---|---|
| `debited` | El débito se asentó en el ledger | **Después del commit.** El débito corre dentro de la transacción de la confirmación: si después falla otro paso, todo se revierte y el comando se reintenta. Contarlo en el momento sumaría un débito que nunca existió por cada reintento |
| `rejected` | El débito dejaba el saldo en negativo (`NegativeBalanceDebitException`, `HOLD_REJECTED` con `INSUFFICIENT_BALANCE`) | En el momento de rechazarlo: no se reintenta. No suma a `debited` |

- Las 10 series (2 `result` x 5 `movement_type`) se registran en 0 al arrancar, así que `increase()` ve el primer hecho de cada pod.
- **No cuenta** un monto inválido (`0`, negativo o ausente) ni un tipo de débito nulo: son errores de programación, no de negocio. Tampoco un fallo técnico, que se reintenta.
- Los comandos de holds (crear, confirmar, liberar) no tienen métrica propia: es una decisión pendiente de Nacho.
- Un débito que se asienta sin transacción abierta (solo pasa en pruebas) cuenta en el momento.

#### 5.8.3. `accounting.coins.reversal`

Pedidos de reversión de monedas (`COIN_LEDGER_REVERSAL_REQUESTED`), contados en `CoinReversalRequestHandlerImpl`. Siempre después del commit de la transacción que corresponde.

| Tag | Valores |
|---|---|
| `result` | `completed`, `rejected`, `resent` |
| `reason` | `none` (con `completed` y `resent`) o el motivo de rechazo (con `rejected`) |

| `result` | `reason` | Qué significa |
|---|---|---|
| `completed` | `none` | La reversión se aplicó y su respuesta quedó guardada |
| `rejected` | motivo en minúsculas | Una regla de negocio la rechazó y la respuesta de rechazo se guardó. Mismo punto donde se escribe la auditoría del rechazo |
| `resent` | `none` | Pedido repetido: se reenvió la respuesta guardada, con el mismo `eventId`. No se vuelve a ejecutar la reversión |

Valores de `reason` para `rejected` (los de `CoinLedgerReversalRejectionReason`, ver sección 3.3): `ledger_entry_not_found`, `already_reversed`, `reversal_of_reversal_not_allowed`, `invalid_reason`, `expected_amount_mismatch`, `not_authorized`, `account_state_not_allowed`, `reversal_blocked_by_pending_holds`.

- Las 10 series reales (`completed` y `resent` con `none`, y `rejected` con cada uno de los 8 motivos) se registran en 0 al arrancar, así que `increase()` ve el primer hecho de cada pod. Aparecen en 0 en `/actuator/prometheus` aunque el handler esté apagado (`app.coins.reversal-handler.enabled=false`): el bean de las métricas no depende de ese flag. No se registran combinaciones imposibles (por ejemplo `completed` con un motivo de rechazo).
- Un pedido repetido cuya respuesta guardada tiene la forma vieja (anterior a la respuesta publicada) no se reenvía, y por eso no se cuenta.
- Si otra entrega resolvió el pedido mientras tanto, la rechazada se cuenta como `resent`, no como `rejected`.
- Un mensaje mal formado que va al DLT **no** se cuenta acá: lo cuenta `accounting.messaging.dlt`. Tampoco un fallo técnico, que se reintenta.

#### 5.8.4. Consultas PromQL de ejemplo (para los paneles)

Son contadores acumulados desde que arranca el proceso: se consultan con `rate(...)` o `increase(...)`, nunca con el valor crudo. Las series de crédito, débito y reversión nacen en 0 al arrancar (las tres métricas de monedas).

| Panel | Consulta |
|---|---|
| Rechazos de reversión por motivo | `sum by (reason) (rate(accounting_coins_reversal_total{result="rejected"}[5m]))` |
| Reversiones aplicadas por hora | `sum(increase(accounting_coins_reversal_total{result="completed"}[1h]))` |
| Pedidos repetidos reenviados | `sum(increase(accounting_coins_reversal_total{result="resent"}[1h]))` |
| Reversiones por resultado | `sum by (result) (rate(accounting_coins_reversal_total[5m]))` |
| Créditos de desafío por hora | `sum(increase(accounting_coins_credit_total{result="credited"}[1h]))` |
| Créditos rechazados por monto inválido | `sum(increase(accounting_coins_credit_total{result="rejected"}[1h]))` |
| Duplicados de un intento ya liquidado | `sum(increase(accounting_coins_credit_total{result="already_settled"}[1h]))` |
| Proporción de créditos rechazados | `sum(rate(accounting_coins_credit_total{result="rejected"}[15m])) / sum(rate(accounting_coins_credit_total[15m]))` |
| Débitos confirmados por hora | `sum(increase(accounting_coins_debit_total{result="debited"}[1h]))` |
| Débitos rechazados por saldo insuficiente | `sum(increase(accounting_coins_debit_total{result="rejected"}[1h]))` |
| Proporción de débitos rechazados | `sum(rate(accounting_coins_debit_total{result="rejected"}[15m])) / sum(rate(accounting_coins_debit_total[15m]))` |
| Débitos por tipo | `sum by (movement_type) (rate(accounting_coins_debit_total{result="debited"}[5m]))` |

- Las proporciones dan `NaN` si no hubo créditos o débitos en la ventana: en Grafana conviene mostrarlo como "sin datos".
- Alerta posible: `increase(accounting_coins_credit_total{result="rejected"}[15m]) > 0` indica que Motor está mandando un monto de monedas inválido en un desafío aprobado.

### 5.9. Propiedades y estado actual

| Propiedad | Valor hoy | Efecto |
|---|---|---|
| `app.coins.reconciliation.enabled` | `true` | Crea el servicio de conciliación y el endpoint de reporte por curso |
| `app.coins.reconciliation.job-enabled` | **`true`** | Crea el job programado. Necesita también la propiedad anterior |
| `app.coins.reconciliation.cron` | `0 0 4 * * *` | Horario del job (UTC) |
| `app.coins.reconciliation.batch-size` | `200` | Cuentas por lote |
| `accounting.messaging.scheduling-enabled` | `true` por defecto | Activa `@EnableScheduling`: sin esto ningún job programado corre |

- Los perfiles `dev` y `prod` no cambian ninguna de estas propiedades: heredan los valores de arriba.
- **El job viene prendido por defecto** (tarea F0.2 del sprint 2). Para apagarlo en un entorno: `app.coins.reconciliation.job-enabled=false`, o `accounting.messaging.scheduling-enabled=false` (que apaga todos los jobs programados). Apagado, la única forma de conciliar es el endpoint de reporte por curso.

## 6. Cómo correr las pruebas de monedas

Todo se corre parado en `tpi-accounting/`, con el wrapper de Maven (fija la versión 3.9.15 para todo el equipo). Las pruebas de monedas están en `src/test/java/ar/edu/utn/frc/tup/p4/coins/`.

### 6.1. Comandos

Solo monedas, sin el resto del repositorio:

```bash
./mvnw test -Dtest='ar/edu/utn/frc/tup/p4/coins/**/*Test'
```

Solo las que **no** necesitan Docker (todas menos `coins/integration`):

```bash
./mvnw test -Dtest='ar/edu/utn/frc/tup/p4/coins/**/*Test,!ar/edu/utn/frc/tup/p4/coins/integration/**'
```

Solo las de MySQL real (necesitan Docker):

```bash
./mvnw test -Dtest='ar/edu/utn/frc/tup/p4/coins/integration/*Test'
```

Una sola clase:

```bash
./mvnw test -Dtest=LedgerReversalServiceTest
```

Todo el repositorio, con Checkstyle y PMD. La integración continua lo corre solo en los PR hacia `main` y `release/**` (`verify.yml`), y sin el wrapper. En un PR hacia `develop`, este comando local es la única prueba:

```bash
./mvnw verify
```

`verify` revisa todo el árbol, no solo monedas: un archivo ajeno con violaciones también rompe el build.

### 6.2. Qué necesita cada grupo

| Grupo | Base de datos | Docker |
|---|---|---|
| Unitarias | Ninguna (Mockito o JUnit puro) | No |
| Integración con H2 | H2 en memoria con el esquema de monedas (`testconfig`) | No |
| Integración con MySQL real | MySQL 8 en un contenedor, con todas las migraciones de Flyway | **Sí** |

- **MySQL real.** Las clases de `coins/integration` heredan de `AbstractCoinsMySqlIntegrationTest`, que extiende `AbstractMySqlIntegrationTest`: levanta un `MySQLContainer` (`mysql:8.0`) con Testcontainers y corre las migraciones a mano antes de que arranque el contexto.
- **Contenedor compartido.** Se arranca una sola vez por ejecución y lo usan todas las clases que heredan de esa base. Cada clase tiene que limpiar los datos que crea.
- **Por qué existe MySQL real.** Las claves foráneas, los `CHECK` y el comportamiento de zonas horarias solo se demuestran en MySQL. H2 no los prueba.
- **Docker.** Tiene que estar corriendo antes de lanzar las clases de MySQL real. Sin Docker, esas clases fallan al arrancar el contenedor.

### 6.3. Qué clases hay

**Unitarias** (`coins/`, `coins/history/`):

| Clase | Qué prueba |
|---|---|
| `LedgerWriteServiceTest` | Escritura de asientos (`recordEntry`, crédito y débito) |
| `LedgerReversalServiceTest` | Reglas de la reversión |
| `CoinsCreditServiceTest` | Crédito por desafío |
| `CoinReversalRequestHandlerTest` | Handler del pedido de reversión |
| `CoinReversalEventTypeTest` | Enum de tipos de evento de la reversión |
| `CoinsLedgerEntryEntityTest` | Invariantes de la entidad del asiento |
| `BalanceReconciliationServiceTest` | Servicio de conciliación |
| `CoinsReconciliationJobTest` | Job de conciliación |
| `CoinsHistoryServiceTest` | Servicio del historial |
| `LedgerQueryServiceTest` | Lectura del ledger |
| `LedgerHistoryQueryTest` | Validación de página, tamaño y ventana |

**Integración con H2** (base H2 en memoria; la mayoría usa un contexto reducido de `testconfig`, con los puertos simulados. Las dos del historial, en `coins/history/`, levantan un contexto de Spring propio sobre H2):

| Clase | Qué prueba |
|---|---|
| `CoinsLedgerPersistenceTest` | Persistencia del ledger |
| `CoinsLedgerWriteIntegrationTest` | Escritura de asientos de punta a punta |
| `CoinsLedgerReversalIntegrationTest` | Reversión de punta a punta |
| `CoinReversalRequestHandlerIntegrationTest` | Pedido de reversión, respuesta e idempotencia |
| `CoinsLedgerReconciliationIntegrationTest` | Conciliación sobre datos reales |
| `TestCoinsOutboxPortTest` | El outbox de prueba que usan estas suites |
| `CoinsHistoryIntegrationTest` | Historial completo: controller, seguridad y servicios |
| `CoinsHistoryControllerTest` | Autorización, roles y parámetros de las rutas del historial (servicio simulado) |

**Integración con MySQL real** (`coins/integration/`):

| Clase | Qué prueba |
|---|---|
| `CoinsAccountAdapterMySqlIntegrationTest` | Adaptador de la cuenta |
| `CoinsOutboxAdapterMySqlIntegrationTest` | Adaptador del outbox |
| `CoinsIdempotencyAdapterMySqlIntegrationTest` | Adaptador de idempotencia |
| `CoinsReconciliationMySqlIntegrationTest` | Conciliación contra MySQL |
| `CoinsEnabledApplicationMySqlIntegrationTest` | La aplicación completa con los flags de monedas prendidos |
| `CoinsChallengeCreditOnceMySqlIntegrationTest` | Un crédito por intento y cuenta: la guarda y el índice `uq_coins_ledgers_challenge_credit` |
| `CoinsPurchaseDebitMySqlIntegrationTest` | Débito de compra: `BALANCE_DEBITED` completo (claves exactas), su envoltorio y orden respecto de `HOLD_CONFIRMED`, la cadena de saldos de dos compras con conciliación, y el payload de `BALANCE_DEBITED` de una subasta (`AUCTION_WIN_DEBIT`) |
| `CoinsPurchaseDebitAtomicityMySqlIntegrationTest` | Si falla el outbox al confirmar una compra no queda nada (saldos, hold, asientos, eventos) y el reintento la completa |

`CoinsAccountHandleStub` es un auxiliar de pruebas, no una prueba.

### 6.4. Pruebas de otros dominios que tocan monedas

Están fuera del paquete `coins`, así que los comandos de arriba no las corren:

| Clase | Qué toca de monedas |
|---|---|
| `challenges/ChallengeSettlementRejectionsMySqlIntegrationTest` | Rechazos `INVALID_COINS_AWARDED` (de un `NORMAL`; un LLM nunca se rechaza por el monto), el `NORMAL` aprobado con `0`, que se liquida sin acreditar (con y sin vida en juego, y su segundo cierre), `ATTEMPT_ALREADY_SETTLED` y `ATTEMPT_ALREADY_ABORTED`, el cierre repetido de un LLM aprobado y el aprobado después de una anulación sin hold, que no acredita |
| `challenges/ChallengeSettlementKafkaMySqlIntegrationTest` | El `CHALLENGE_CREDIT` por un broker de Kafka real: camino feliz, publicación duplicada del mismo mensaje (dos registros, un `eventId`, un solo asiento) y reintento tras una falla técnica. Su base es `AbstractChallengeKafkaFlowMySqlIntegrationTest` (broker y grupo propios) |
| `challenges/ChallengeRejectionsKafkaMySqlIntegrationTest` | Por el broker real y el listener real: rechazo por cuenta inactiva o inexistente (sin reintentos, sin DLT, con su línea de auditoría), salida por el relay (key `studentId:courseId`), mal formado directo al DLT, `eventType` ajeno ignorado y la configuración del commit de offsets. Mismo contexto, broker y grupo que la anterior |
| `services/impl/challenges/ChallengeResolutionServiceImplTest` | Crédito y rechazo en la liquidación |
| `coinholds/HoldTransactionServiceImplTest` y `coinholds/HoldCommandsMySqlIntegrationTest` | Débito por confirmación de hold |
| `support/CoinsCreditFixtures` y `support/CoinsCreditFixturesIntegrationTest` | Datos de apoyo para los créditos |

### 6.5. Recorrido de la acreditación por desafío y sus pruebas

Motor reserva con `POST .../courses/{courseId}/challenge-reservations` (rol `MS` y su scope, `ChallengeReservationController`). Con `lifeAtStake = true` se crea el hold de vida y se reservan los ítems; con `false`, solo los ítems. Al cerrar el intento llega `CHALLENGE_COMPLETED` por `challenges.events`: `ChallengeEventsInboundHandler` lo pasa a `ChallengeResolutionServiceImpl`, que delega en `ChallengeLiquidationFlow`, y este en `ChallengeAttemptSettler`. Un aprobado llama a `CoinsCreditServiceImpl.applyChallengeCredit`, que asienta un `CHALLENGE_CREDIT` con `sourceReferenceId` igual al id del intento y escribe `BALANCE_CREDITED` en el outbox. Todo ocurre en la misma transacción que la vida y los ítems; al final `ChallengeLiquidationReporter` escribe `LIQUIDATION_APPLIED`. Un desaprobado nunca acredita monedas.

Las pruebas de punta a punta usan MySQL real. Las de `ChallengeFlow…`, `ChallengeSettlementRejections…` y `ChallengeSettlementAtomicity…` entregan los eventos por el despacho común, sin broker; su base es `challenges/AbstractChallengeFlowMySqlIntegrationTest`, un auxiliar y no una prueba. Las dos de Kafka (ver 6.4) usan un broker y el listener reales.

| Paso o regla | Clase de prueba | Qué se afirma |
|---|---|---|
| Reserva | `challenges/ChallengeFlowEndToEndMySqlIntegrationTest` | La reserva por HTTP crea el hold `PENDING`, reserva una vida y el ítem equipado, y no publica nada |
| Aprobado que acredita | `challenges/ChallengeFlowEndToEndMySqlIntegrationTest` | Saldo, un solo `CHALLENGE_CREDIT`, ítem consumido y exactamente `BALANCE_CREDITED`, `ITEM_CONSUMED` y `LIQUIDATION_APPLIED` |
| Contenido del asiento y del evento | `challenges/ChallengeFlowEndToEndMySqlIntegrationTest` | Con saldo inicial 100.00 y crédito 37.50: monto, saldo posterior 137.50, tipo y `sourceReferenceId` igual al id del intento; el payload de `BALANCE_CREDITED` con sus diez claves exactas y sus valores |
| Monto inválido en un aprobado | `challenges/ChallengeSettlementRejectionsMySqlIntegrationTest` | En un `NORMAL`: monto negativo (`-5.00` y `-0.01`), `coins` en `null` o `resources` sin `coins` terminan en `LIQUIDATION_REJECTED` con `INVALID_COINS_AWARDED`: no se acredita, el hold sigue `PENDING` y el ítem `RESERVED`. Un LLM no entra acá: nunca acredita |
| LLM aprobado con `coins` en `0` o ausente | `challenges/ChallengeFlowEndToEndMySqlIntegrationTest` | El saldo no cambia, ningún `CHALLENGE_CREDIT`, el ítem se consume y salen exactamente `ITEM_CONSUMED` y `LIQUIDATION_APPLIED` (sin `BALANCE_CREDITED`); también con hold de vida (queda `RELEASED` con `CHALLENGE_APPROVED` y `current_lives` no cambia). Unitarios en `ChallengeResolutionServiceImplTest` y, para `null`, en `ChallengeClosurePayloadReaderTest` |
| LLM aprobado con un monto (positivo o negativo) | `challenges/ChallengeIgnoredDataAuditMySqlIntegrationTest` | No acredita: saldo sin cambio, ningún `CHALLENGE_CREDIT`, ítem consumido, exactamente `ITEM_CONSUMED` y `LIQUIDATION_APPLIED`, y una sola línea `COINS_IGNORED_IN_LLM` con el monto |
| Cierre repetido de un LLM aprobado | `challenges/ChallengeSettlementRejectionsMySqlIntegrationTest` | `ATTEMPT_ALREADY_SETTLED`, con el ítem `CONSUMED` y también sin hold ni ítems (desde 2026-10-14 lo decide `challenge_settlements`) |
| Mismo `eventId` repetido | `challenges/ChallengeSettlementRejectionsMySqlIntegrationTest` | Se descarta: un solo asiento y el saldo no cambia |
| Otro `eventId` del mismo intento | `challenges/ChallengeSettlementRejectionsMySqlIntegrationTest`, `challenges/ChallengeSettlementAtomicityMySqlIntegrationTest` | `ATTEMPT_ALREADY_SETTLED`, con y sin hold, sin segundo crédito; también con los dos cierres al mismo tiempo |
| Aprobado después de una anulación | `challenges/ChallengeSettlementRejectionsMySqlIntegrationTest` | `ATTEMPT_ALREADY_ABORTED`, con y sin hold: ningún `CHALLENGE_CREDIT` y el saldo no cambia |
| Desaprobado sin crédito | `challenges/ChallengeFlowEndToEndMySqlIntegrationTest` | No hay `CHALLENGE_CREDIT`; solo se publican `LIFE_DEBITED` y `LIQUIDATION_APPLIED` |
| Aprobado sin vida en juego | `challenges/ChallengeFlowEndToEndMySqlIntegrationTest`, `challenges/ChallengeSettlementRejectionsMySqlIntegrationTest` | Sin hold se acredita igual y no se toca la vida; un aprobado nunca reservado se liquida |
| Todo o nada | `challenges/ChallengeSettlementAtomicityMySqlIntegrationTest` | Si falla un colaborador (crédito, vida o ítem) o falla justo después de `LIQUIDATION_APPLIED`, no sobrevive nada (saldo, hold, ítem, idempotencia, fila de `challenge_settlements` ni eventos) y el reintento liquida. Los tres colaboradores corren en la transacción del orquestador |
| Baja de cuenta y liquidación en paralelo | `challenges/ChallengeSettlementAtomicityMySqlIntegrationTest` | Sin deadlock, la cuenta queda inactiva y el hold `RELEASED`. Si gana la liquidación acredita (`CHALLENGE_APPROVED`); si gana la baja no acredita y se rechaza con `ACCOUNT_INACTIVE` |
| Broker real: entrada | `challenges/ChallengeSettlementKafkaMySqlIntegrationTest` | Camino feliz, publicación duplicada del mismo mensaje (un solo asiento) y reintento tras una falla técnica |
| Broker real: salida por el relay | `challenges/ChallengeRejectionsKafkaMySqlIntegrationTest` | El relay publica `BALANCE_CREDITED` y `LIQUIDATION_APPLIED` en `accounting.events` con key `studentId:courseId`, `eventVersion` 1, `producer` y `eventId` propio; en `LIQUIDATION_APPLIED`, además, el `correlationId` es el `eventId` original de Motor. No vuelve a afirmar el monto ni el `sourceReferenceId`: eso lo hace la prueba del contenido |

**Qué no cubre.** Un aprobado reenviado con otro `eventId` no tiene prueba por el broker real: el comportamiento no depende del transporte y lo cubre el despacho común (`ChallengeSettlementRejectionsMySqlIntegrationTest`). Ninguna prueba usa el Motor real de la plataforma compartida: todas mandan mensajes con el formato de Motor.

## 7. Pendientes

Lo que hoy no coincide entre el código, los documentos y los contratos, o que no está confirmado. El texto de las secciones anteriores describe el comportamiento actual.

### 7.1. Cambios de código a revisar

| Tema | Hoy | Qué hay que revisar |
|---|---|---|
| `description` en el evento de ledger | `CoinLedgerEventPayload` la publica: nula en `COINS_REVERSAL` y en el crédito por desafío, y con texto ("Coin hold … confirmed") en los débitos | Si el campo se puede sacar de la firma del evento. Es un cambio de contrato: afecta al AsyncAPI, al modelo, a los tests y a los consumidores de `BALANCE_CREDITED` y `BALANCE_DEBITED` |
| `expectedAmount` opcional | `LedgerReversalServiceImpl` acepta `null` y no compara. El handler de entrada y el AsyncAPI lo exigen | Que el servicio también lo exija, para que ningún otro llamador reverse sin confirmar el monto |
| `actorId` ausente | Por Kafka va al DLT. En `reverseTransaction`, un `actorId` nulo daría `NOT_AUTHORIZED`, pero ese camino no se alcanza | Unificar el criterio: DLT o rechazo contestado a Backoffice |
| Cuenta inexistente en una reversión | `AccountNotFoundException` no está mapeada: es un fallo técnico (reintentos y DLT) | Si se mapea a un motivo de rechazo o se deja como invariante, porque la FK del asiento impide que ocurra |
| Métricas de los comandos de holds | `accounting.coins.debit` existe (sección 5.8.2), pero todavía no hay contadores de los comandos de holds (crear, confirmar, liberar y sus rechazos) | Si se suman (`accounting.holds.*`) y con qué tags. Es decisión de Nacho |
| Pruebas que faltan | Ningún test fija: el formato de `createdDatetime` en la respuesta del historial, el comportamiento ante un `from` o `to` sin zona, ni los casos de la reversión con `expectedAmount` nulo, `actorId` nulo o cuenta inexistente | Agregar las pruebas que fijen cada comportamiento (los de reversión, junto con los cambios de arriba) |

### 7.2. Documentación a alinear

`docs/accounting-modelo.md` difiere del código en monedas:

- El ejemplo del pedido de reversión usa ids que no son UUID (`le-3250`, `admin-42`). El handler exige UUID, así que un pedido así va al DLT.
- `reverseTransaction` figura con `eventId` y con transacción propia. El código recibe `expectedAmount`, no recibe `eventId` y exige una transacción ya abierta.
- `appendCreditEntry` ya no existe (#517): el crédito de un desafío va por `post`, que escribe el asiento y mueve el saldo juntos y verifica `balanceAfter`. Las monedas a mano usan `postAll`, la misma regla para un lote, con un solo flush para todos los saldos (#520, COIN-02). La recompensa del cofre y la reversión de un asiento también van por `post`; la reversión de un intento con varios asientos va por `postReversal`, que verifica toda la cadena de `balanceAfter` antes del primer asiento y mueve el saldo una vez por el neto: un paso intermedio puede quedar por debajo de lo reservado si el siguiente lo devuelve, porque la regla de los holds pendientes es sobre el neto (#552). Un neto que es débito y deja al descubierto lo reservado corta con `CRITICAL:` sin escribir (respaldo: antes lo rechaza `REVERSAL_BLOCKED_BY_PENDING_HOLDS`). Solo acepta `COINS_REVERSAL`; cualquier otro movimiento va por `post` (#517).
- La firma de `appendDebitEntry` del modelo no coincide con la real (`accountId`, `amountMagnitude`, `CoinDebitType`, `orderId`, `description`).
- No menciona `REVERSAL_BLOCKED_BY_PENDING_HOLDS`, `COIN_LEDGER_REVERSAL_COMPLETED` ni `COIN_LEDGER_REVERSAL_REJECTED`, ni el endpoint `GET .../coins-reconciliation`.
- No documenta el tamaño de página por defecto (20) ni el máximo (100) del historial.
- Nombra `BalanceReconciliationJob`. En el código son `BalanceReconciliationServiceImpl` y `CoinsReconciliationJob`.

### 7.3. Sin confirmar con otros equipos

| Tema | Con quién | Estado |
|---|---|---|
| Nombres y payload de `COIN_LEDGER_REVERSAL_COMPLETED` y `COIN_LEDGER_REVERSAL_REJECTED` | Backoffice y Notifications | Propuesta. En el AsyncAPI figuran `handler-only`, sin prueba contra un broker real |
| `LIQUIDATION_REJECTED`: Motor lo consume y guarda `reason` e `invalidFields` (`reason` en `VARCHAR(64)`) | Motor | Confirmado (tpi-engine-challenge#123) |
| Reversión de un crédito "ya consumido" | Equipo y cátedra | Sin criterio: no hay evidencia contable que relacione un gasto con un crédito |
| Crédito posterior a una deuda | Equipo y cátedra | Hoy el crédito siempre suma. Falta que el contrato del proyecto lo confirme |
| Débitos por subasta (`AUCTION_WIN_DEBIT`) | Persona 4 y Mercado | Probados de punta a punta contra un broker real: `HoldCommandsKafkaIntegrationTest` (create, increase, confirm, liberación, extensión y vencimiento de la oferta; HU55 T03) |
| Reversión de Backoffice: handler apagado por defecto (`app.coins.reversal-handler.enabled=false`) | Equipo | Decisión del 2026-10-08 (issue #136): queda apagado hasta que haya un requisito del PRD. Ver la sección 2.4 |
| `LIQUIDATION_REJECTED` en `contratos-kafka` | Notifications | Resuelto (tpi-notifications#126, cerrada el 2026-10-09): ya lo lista, junto con `LIQUIDATION_APPLIED`, y remite a nuestro AsyncAPI para los motivos |

## 12. Monedas movidas a mano (`POST .../coin-grants`)

Un profesor o un admin acredita o quita un monto a un alumno (`SINGLE`) o a una lista (`SELECTED`). `ALL_ACTIVE` sigue en el código, pero el PO no lo pidió y está apagado: para una lista completa, el front manda todos los ids. Accounting no decide el monto: lo valida y lo asienta. Es un movimiento nuevo con motivo y actor, no una corrección ni una reversión.

**Estado.** `app.coins.grant.enabled` está **prendido en el perfil prod** (`application-prod.properties`, `${COIN_GRANT_ENABLED:true}`) y apagado en el perfil base y en dev, con `false` fijo: el perfil base no lee `COIN_GRANT_ENABLED`, porque el compose la pasa siempre (`true` por defecto) y en `dev`, sin `app.accounts.queries-enabled`, el servicio no arrancaría. En prod se apaga sin un build con `COIN_GRANT_ENABLED=false` en el `.env` del despliegue, que el compose (`.tpi/platform/docker-compose.yml`) le pasa al contenedor. El flag prende las seis rutas de esta sección: el ajuste, sus dos policy, el listado de ajustes, los saldos de la cohorte y la anulación. Se prendió con sus condiciones cumplidas:

- La lista de conceptos la confirmó el PO (según informó Bruno Lalomia, 2026-11-08).
- `accounting.coins.grant` está en el catálogo de Compose (tpi-system-compose#363), con `default_packs: [ADMIN, PROFESSOR]`.
- Users suma el código a esos packs con `FactoryPackSeeder` **al arrancar**. Hay que reiniciarlo después de un cambio del catálogo: sin eso, con `AUTHZ_MODE=on`, la policy responde 403 y el front no muestra el ajuste. Las organizaciones con packs propios no lo reciben solas.
- Notifications avisa al alumno con monto y motivo (tpi-notifications#417, #418).
- Front: los paneles del profesor (2026-P4-FE/2026-PIV-TPI-FE#2425) y del admin (#2426) están mergeados.

**Respuestas del PO (2026-11-06).** Lo que es configuración vive en `CoinGrantProperties` (`app.coins.grant.*`):

| Propiedad | Por defecto | Qué decide |
|---|---|---|
| `allowed-roles` | `PROFESSOR,ADMIN` | Quién puede. La persona con los dos roles actúa como ADMIN si ese rol está permitido |
| `allowed-targets` | `SINGLE,SELECTED` | Cómo se eligen los alumnos |
| `debit-enabled` | `true` | Si también se pueden quitar monedas |
| `max-students` | `200` | Tope de alumnos por operación: cuenta los pedidos, o los activos en `ALL_ACTIVE`. Se cambia con `COIN_GRANT_MAX_STUDENTS`, que el compose de despliegue pasa al contenedor (#543). `COIN_GRANT_MAX_STUDENTS=` (vacío) en el `.env` es sin tope; `0` corta el arranque (`@Positive`) |

**Tope del monto.** Lo define el admin, por organización, en el parámetro de Backoffice `t08.coin_grants.max_amount` (`ParameterCatalog`, catálogo 5, con `scope = ORGANIZATION` desde la #493). `CoinGrantLimits` lo lee de la caché de `HoldParametersCache`, que se refresca cada 5 minutos, así que la llamada a Backoffice nunca corre dentro de la transacción. Vale por alumno y por ajuste, inclusive, sin acumulado: 50 monedas a 30 alumnos pasan con un tope de 100. Vale para crédito y débito, y también para el admin. Arranca en 1.000.000 (`COIN_GRANT_MAX_AMOUNT_DEFAULT`), que en la práctica es sin tope, y va de 1 a 1.000.000. Si Backoffice no responde, queda el último valor leído o el de fábrica. Requiere `app.holds.commands.enabled`, que es donde se crea la caché.

**Conceptos.** `CoinGrantConcept` es la lista predefinida, cada uno con las operaciones que admite. `GET .../policy` la publica y el pedido manda `concept`. `OTHER` exige `reason`; los demás lo rechazan. Al ledger va un solo texto, el `label` o lo que escribió la persona, en `description`, así que no hay migración. Cambiar la lista es un cambio de código. Los montos del ejemplo del PO no se aplican: el monto es libre.

**Flujo.** `CoinGrantServiceImpl`, sin transacción: identidad, autorización (llama a Cursos) y forma de `student_ids`. `CoinGrantWriter`, en una transacción READ COMMITTED: registra el `grant_id`, aplica la configuración y el tope de alumnos, rechaza una cohorte archivada, bloquea las cuentas en orden de `id` y relee el estado con el lock, controla el saldo máximo, escribe un asiento por alumno y guarda la respuesta.

**Reglas.**

- **Idempotencia:** el `grant_id` lo genera el cliente y se registra en `processed_events` (`event_type = COIN_GRANT`), con la respuesta y una huella del pedido en `result_payload`. Un reintento con la misma huella devuelve lo guardado (200), aunque la configuración haya cambiado después; con otra huella, o con el id de un mensaje de Kafka, es 409. Segunda defensa: `uq_coins_ledgers_manual_grant`.
- **Todo o nada, salvo los aislados:** un alumno sin cuenta, inactivo o, en un débito, sin saldo disponible queda en `skipped` y el resto sigue. Si no queda nadie es 422. Un rechazo revierte todo, también el registro del `grant_id`.
- **Nadie se asigna monedas a sí mismo (decisión del equipo, 2026-11-19, #524):** la persona que hace la operación nunca la recibe, en ningún caso: crédito o débito, profesor o admin, y con cualquier destino. Un profesor puro no tiene cuenta en la cohorte, pero alguien que es docente asignado y además está matriculado sí la tiene (el doble rol del #384). Su cuenta queda en `skipped` con `SELF_GRANT`, también en `ALL_ACTIVE` (donde una cuenta inactiva, en cambio, se omite sin avisar), y el resto sigue; si era el único destinatario es 422 `NO_ELIGIBLE_STUDENTS`. Se compara el `X-User-Id` del pedido con el `student_id` de cada cuenta, sin preguntarle a Cursos.
- **Saldo máximo:** ningún crédito deja el `total_balance` por encima de 9.999.999.999,99. Si a un solo alumno le pasaría, se rechaza la operación entera con 422 `ACCOUNTING_COIN_GRANT_BALANCE_OVERFLOW` (`CoinGrantRejection.BALANCE_OVERFLOW`), a diferencia de `skipped`: un alumno inactivo o sin saldo es una situación de ese alumno, y un monto así casi seguro es un error de tipeo que vale para todos. El monto nunca se ajusta.
- **Tope de alumnos antes del lock:** una operación rechazada no hace esperar a nadie. Con `student_ids` se compara el largo de la lista; con `ALL_ACTIVE` se cuentan los activos con una lectura sin lock. Si alguien se matricula en ese momento, el tope puede pasarse por esa diferencia. **Por qué 200 por defecto (#543, COIN-02 de #520):** la operación bloquea a todos los destinatarios hasta el commit, unos 7 ms por alumno medidos contra MySQL (`CoinGrantFlushMySqlIntegrationTest.measure`). Con unos 600 alumnos, un hold, una liquidación o un premio del cofre sobre uno de ellos espera más que `innodb_lock_wait_timeout` (5 s) y falla; con 200 espera alrededor de 1,5 s. Reemplaza a la decisión del 2026-11-06 de no poner tope. Una cohorte más grande se reparte en varias operaciones. Aparte de ese tope, el cuerpo admite como mucho 1000 elementos en `student_ids` (`CoinGrantRequest.MAX_STUDENT_IDS`, 2026-11-14), aunque `max-students` quede vacío. Una lista más larga es 400 `VALIDATION_ERROR` sobre `studentIds`, antes de llamar a Cursos; debajo de 1000, el que responde es `max-students` (`TOO_MANY_STUDENTS`).
- **Débito:** solo sobre lo disponible (`total - reservado`). Nunca toca un hold, nunca deja el saldo negativo y nunca descuenta una parte (decisión de Nacho, 2026-11-05; el PO no lo objetó).
- **El motivo viaja en el evento** para que Notifications lo muestre. Es la diferencia con una reversión, cuyo motivo no se publica. El texto de `OTHER` es libre: no tiene que llevar datos personales (decisión de Nacho, 2026-11-05).
- **Dashboard:** los dos tipos cuentan en `earned`, con su signo. Es la opción A de la pregunta abierta sobre mostrarlo aparte.
- **Quién lo hizo:** `GET .../economy/movements` trae el motivo en `coins.description` y a la persona en `requested_by` y `requested_by_role`. El historial del alumno trae el motivo, no quién.

**Corrección.** Un ajuste equivocado se anula con `POST .../coin-grants/entries/{ledgerEntryId}/void` (un ADMIN, o el profesor que hizo el ajuste; ver abajo), si el alumno todavía tiene esas monedas disponibles.

**Métrica:** `accounting.coins.grant`, tags `result` (`applied`, `replayed`, `rejected`), `action` (`credit`, `debit`) y `reason`. **Auditoría:** `COINS_GRANTED`.

**Vista de la organización (tpi-accounting#477, para la pantalla del admin).** Solo lectura, para el ADMIN de la organización (`authorizePlatformAdmin`), con el mismo flag:

- `GET /coin-grants/entries` (`accounting.economy.read`): todos los ajustes de las cohortes de la organización, una fila por alumno, del más nuevo al más viejo, con filtros opcionales `course_id`, `requested_by`, `student_id`, `operation`, `voided`, `from` y `to`, y página de hasta 100. La organización sale del pedido, nunca de un parámetro. No suma montos: cada fila es un asiento.
  - `voided`, `voided_datetime`, `voided_by` y `void_entry_id` salen del asiento de reversión que apunta al ajuste (`reversion_of_id`): el ajuste nunca se modifica, porque el ledger es inmutable.
  - `concept` se deduce del texto del asiento: si coincide con el `label` de un concepto de esa operación, es ese concepto; si no, `OTHER` y el texto va en `reason`. Límite: un texto propio idéntico al `label` de un concepto se lee como ese concepto.
  - Sin nombres ni legajos: el front los resuelve por `student_id` y `requested_by`. Deja la línea de auditoría `COIN_GRANT_ENTRIES_QUERY`.
- `GET /coin-grants/policy` (`accounting.coins.grant`, solo ADMIN): la misma respuesta que la de una cohorte, más `can_void`, para mostrar el botón antes de elegir el curso. 403 si quien llama no es ADMIN o si `allowed-roles` no incluye a ADMIN. `can_void` es `true`: quien llega a esa respuesta es ADMIN y puede anular.
- `GET /courses/{courseId}/accounts/balances` (`accounting.coins.grant`, la misma autorización que el ajuste): los saldos de las cuentas de la cohorte para el panel, para ofrecer solo a quien tiene cuenta activa y mostrar el disponible antes de descontar. `available_balance` se calcula al responder (total menos reservado), nunca se guarda. `status` `ACTIVE` por defecto. La autorización llama a Cursos antes de abrir la transacción de lectura.
- `POST /courses/{courseId}/coin-grants/entries/{ledgerEntryId}/void` (`accounting.coins.grant`, ADMIN de la organización o el profesor que hizo el ajuste): anula un ajuste. `CoinGrantVoider`, en una transacción READ COMMITTED: registra el `void_id` (un reintento con los mismos datos responde lo mismo; con otros, `VOID_ID_CONFLICT`), rechaza una cohorte archivada, busca el ajuste en esa cohorte y organización, rechaza uno ya anulado, bloquea la cuenta y controla el saldo, y escribe la reversión con `LedgerReversalService.reverseTransaction`, la misma de siempre: un `COINS_REVERSAL` con `reversion_of_id` y el `MOVEMENT_REVERSED` en el outbox. El ajuste nunca se modifica.
  - **Reglas (decisión 2026-11-07, Nacho, con la propuesta de tpi-accounting#477; reemplazan las preguntas al PO de esa issue):** anula un ADMIN de la organización, cualquier ajuste de la cohorte, o el profesor que hizo el ajuste (el `requested_by` del asiento), solo los suyos: otro profesor recibe `VOID_NOT_AUTHOR` (403). Los dos pasan por la misma autorización que el ajuste (`authorizeCoinGrant`). Un asiento por vez, no el `grant_id` entero. Anular una acreditación solo quita monedas disponibles: si el alumno ya las gastó o las tiene reservadas, `VOID_INSUFFICIENT_BALANCE` y no se escribe nada (nunca deja el saldo negativo ni anula una parte). Anular un descuento devuelve las monedas, hasta el saldo máximo (`VOID_BALANCE_OVERFLOW`). Una cuenta inactiva responde el 409 `ACCOUNT_INACTIVE` de siempre.
  - `reason` es opcional; sin él, el asiento lleva "Anulación de un ajuste manual", porque la reversión exige un motivo. Auditoría `COIN_GRANT_VOIDED` (más la `COINS_REVERSAL` que ya escribe la reversión).
- `GET /courses/{courseId}/economy/movements` suma el filtro `requested_by` (repetible, UUID): deja solo los asientos de monedas y vidas que hizo esa persona (un ajuste manual o una reversión). Un movimiento de ítems no tiene persona, así que con ese filtro nunca aparece.

## 13. Devolución de una compra confirmada sin entrega (`PURCHASE_REFUND_REQUESTED`, #435)

Mercado cobró una compra de Créditos de IA (el hold quedó `COMMITTED`) y LLM confirmó que no la entrega: Mercado pide la devolución por `accounting.events` y Accounting revierte el débito con un `COINS_REVERSAL` por el total. Accounting no verifica a LLM ni aplica ningún plazo: eso es de Mercado. Acordado en la issue #435.

**Reglas provisorias, a confirmar con el PO** (decisión del equipo del 2026-11-06, para no frenar el proyecto):

- **Lo pide un servicio, sin una persona detrás.** El asiento lleva el rol `SERVICE` (`ActorRole.SERVICE`, valor nuevo del `ENUM` de `coins_ledgers` y su espejo, `V20261108155800`) y el id fijo de `SystemActor`. Es una excepción a "la reversión directa es solo de un ADMIN": el canal de ADMIN (`COIN_LEDGER_REVERSAL_REQUESTED`) no cambia y sigue apagado. Motor no puede declarar `SERVICE` en un `CHALLENGE_REVERSED`: se lee como `UNAUTHORIZED_ACTOR`.
- **Una cuenta inactiva no recibe la devolución:** se responde `ACCOUNT_INACTIVE` y Mercado deja la orden para revisión manual, igual que `LIFE_PURCHASE_REJECTED`. Está aislada en `LedgerReversalServiceImpl.requireRefundableAccount`: si el PO decide devolver, se cambia ese método.

**Flujo.** `PurchaseRefundInboundHandler` lee la identidad (sin ella, DLT) y `PurchaseRefundProcessor` corre el resto en `CommandReplyProcessor` (READ COMMITTED, idempotencia por `event_id`). `PurchaseRefundServiceImpl` decide en este orden, que es el de los motivos:

1. `amount` positivo (`INVALID_AMOUNT`), `reason` no vacío de hasta 100 caracteres (`INVALID_REASON`) y `llm_order_status` opcional, texto de hasta 64 (`INVALID_LLM_ORDER_STATUS`).
2. La cuenta del alumno y el curso (`ACCOUNT_NOT_FOUND`), que se bloquea antes de leer nada más.
3. El hold (`HOLD_NOT_FOUND`; uno de una cuenta de otra organización se lee igual que uno inexistente, como en `GET /holds/{holdId}`), de esa cuenta y de esa orden (`ORDER_HOLD_MISMATCH`), `DIRECT_PURCHASE` o `AUCTION_BID` con `offer_id` (`HOLD_NOT_REFUNDABLE`) y `COMMITTED` (`HOLD_NOT_COMMITTED`).
4. El débito de la orden: tiene que ser `DIRECT_PURCHASE_DEBIT` o `AUCTION_WIN_DEBIT` (`HOLD_NOT_REFUNDABLE`: el cobro a una oferta perdedora no se devuelve), y su monto, igual a `amount` (`AMOUNT_MISMATCH`). Un hold `COMMITTED` sin exactamente un débito es una inconsistencia: falla técnica, no un rechazo.
5. Si el débito ya tiene su `COINS_REVERSAL`, se responde `PURCHASE_REFUNDED` con ese asiento y no se escribe nada. Si no, se escribe la reversión (`reversePurchaseDebit`) y, con la cuenta inactiva, `ACCOUNT_INACTIVE`.

**Falla técnica.** Un pedido que agota los reintentos (la base caída, o la inconsistencia del paso 4) va al DLT y, además, se responde `PURCHASE_REFUND_REJECTED` con `TECHNICAL_FAILURE` (`PurchaseRefundInboundHandler.onRetriesExhausted`, como el cobro en lote de la #471), para que la orden no quede esperando. No se devolvió nada, así que Mercado puede volver a pedirlo con otro `event_id`. Si un intento anterior ya había confirmado, se reenvía su `PURCHASE_REFUNDED`. Es el único motivo que no es definitivo.

**Idempotencia.** Con el mismo `event_id`, `CommandReplyProcessor` reenvía la respuesta guardada. Con otro, una orden ya devuelta recibe la misma devolución (paso 5): el asiento es uno solo, protegido además por la unicidad de `reversion_of_id`. Dos pedidos a la vez se ordenan por el lock de la cuenta.

**Eventos.** `PURCHASE_REFUNDED` (con `reversal_entry_id` y `original_entry_id`) o `PURCHASE_REFUND_REJECTED`, key `student_id:course_id`. El asiento publica además `MOVEMENT_REVERSED`, como toda `COINS_REVERSAL`, sin el texto del motivo.

**Flag:** `app.coins.purchase-refund.enabled=false`; necesita `app.coins.writer.enabled` y los consumers prendidos. **Métrica:** `accounting.coins.purchase.refund`, tags `result` (`refunded`, `already_refunded`, `rejected`, `resent`) y `reason`. **Auditoría:** `PURCHASE_REFUNDED`.

**Depende de Mercado** para probarse de punta a punta: que mande `offer_id` en `HOLD_CREATE_REQUESTED` de Créditos de IA (sin él, toda devolución es `HOLD_NOT_REFUNDABLE`) y que LLM tenga el cierre definitivo de una orden sin entrega.

## 14. Premio en monedas de un cofre de la tienda (`CHEST_REWARD_CREDIT`, #419)

Mercado vende cofres en su tienda como una compra directa (`DIRECT_PURCHASE`). Cuando el cofre sale con un premio
en monedas, Mercado publica `CHEST_REWARD_CREDIT` en `market.events`, en la misma transacción que pasa la orden a
`CONFIRMED`, o sea después de nuestro `HOLD_CONFIRMED` (DEC-034 de Mercado). **No espera respuesta.** Lo atiende
`ChestCoinPrizeInboundHandler` y lo acredita `ChestCoinPrizeServiceImpl`.

No es el premio del minijuego del cofre en el mapa: ese llega por HTTP (`POST .../chest-rewards`, #417) y se
asienta como `CHEST_REWARD_CREDIT`. El de la tienda tiene su propio tipo, **`CHEST_COIN_PRIZE_CREDIT`**: monto
positivo, sale en `BALANCE_CREDITED`, fase `ORDER` y `source_reference_id` = el `order_id` del cofre, así queda en
la misma transacción que su `DIRECT_PURCHASE_DEBIT` en los movimientos de la cohorte. Cuenta como "ganado" en el
resumen económico.

**Payload:** `student_id`, `course_id`, `order_id` (textos de hasta 36 caracteres) y `amount`, un entero de 1 a
999.999. Un campo desconocido se ignora.

**Una transacción en READ COMMITTED**, con la cuenta bloqueada, en este orden:

1. `registerIfAbsent` del `event_id`: un repetido se descarta.
2. La orden ya tiene su premio (llegó con otro `event_id`): no escribe nada (`ALREADY_APPLIED`), aunque la cuenta
   se haya dado de baja después, igual que el premio del minijuego.
3. La cuenta tiene que estar activa.
4. La orden tiene que haber dejado un `DIRECT_PURCHASE_DEBIT` en esa cuenta.
5. `recordEntry`: asiento, saldo y `BALANCE_CREDITED`, todo junto.

Segunda defensa en la base: `uq_coins_ledgers_chest_coin_prize` (cuenta + orden, solo ese tipo).

**Rechazos (opción A, acordada el 2026-11-08).** Mercado no espera respuesta, así que un premio que no se puede
acreditar va a `market.events.DLT`, sin reintentos y sin escribir nada: la transacción se revierte, el `event_id`
queda libre y el mensaje se puede reprocesar desde el DLT (`docs/runbooks/dlt-y-reprocesamiento.md`).

| Código del DLT | Cuándo |
|---|---|
| mal formado | Payload que no es objeto, identificador ausente, que no es texto, vacío o de más de 36 caracteres, o `amount` que no es un número entero de 1 a 999.999 |
| `ACCOUNT_NOT_FOUND` | No hay cuenta del alumno en esa cohorte y organización (un dato roto: la cuenta existía al cobrar el cofre) |
| `ACCOUNT_INACTIVE` | La cuenta se dio de baja entre el cobro del cofre y el premio. Si el alumno se rematricula, se reprocesa |
| `PURCHASE_NOT_FOUND` | La orden no dejó un `DIRECT_PURCHASE_DEBIT` en esa cuenta |

**Flag:** `app.coins.chest-coin-prize.enabled=true`; necesita `app.coins.writer.enabled` y los consumers prendidos.
**Métrica:** `accounting.coins.chest.coin.prize`, tags `result` (`applied`, `already_applied`, `rejected`) y
`reason`. **Auditoría:** `CHEST_COIN_PRIZE_CREDITED`.

**Pruebas:** `ChestCoinPrizeInboundHandlerTest` (lectura y DLT), `ChestCoinPrizeMetricsTest` y
`ChestCoinPrizeMySqlIntegrationTest` (MySQL real: el `ENUM` y su espejo, el índice único, los repetidos y los tres
rechazos).

## 15. Casino de Mercado (retirado)

El casino de Mercado (ruleta, blackjack y truco, #503) se retiró de Accounting. Ya no se crean holds `CASINO_BUY_IN`
(se rechazan con `INVALID_ORDER_TYPE`), ya no se atiende el comando `GAME_PAYOUT_CREDIT` (uno que llegue tarde va a
`accounting.events.DLT` con `TYPE_RETIRED`, sin respuesta, con un log `CRITICAL:` y la métrica
`accounting.messaging.inbound.disabled`; se compensa a mano con `MANUAL_GRANT_CREDIT`, porque el buy-in ya se cobró) y se borraron la configuración
`app.casino.payout.*`, la métrica `accounting.casino.payout` y su panel.

Las filas ya escritas no se tocan: los ledgers son inmutables (`V20261117184244`) y no se editó ninguna migración. Por
eso siguen en el código `CASINO_BUY_IN_DEBIT` (negativo, `BALANCE_DEBITED`, gasto en la economía de la cohorte) y
`CASINO_PAYOUT_CREDIT` (positivo, `BALANCE_CREDITED`, ganado en la economía de la cohorte), ambos en fase `ORDER`, y el
valor `CASINO_BUY_IN` de `HoldOrderType`, solo para leerlos, mostrarlos y sumarlos. El índice único
`uq_coins_ledgers_casino_payout` queda en la base y no se puede violar porque nadie escribe ese tipo. Un hold
`CASINO_BUY_IN` que haya quedado `PENDING` se puede liberar o vence, pero ya no se puede confirmar (`INVALID_ORDER_TYPE`).

**Pruebas de lectura heredada:** `TransactionPhaseTest`, `CoinLedgerEventTypeTest` y `CoinsLedgerEntryEdgeCasesTest`
(fase, evento y signo) y `HoldTransactionServiceImplTest` (un hold heredado se libera, no se confirma ni se aumenta).
