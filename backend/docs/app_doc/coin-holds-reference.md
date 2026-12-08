# Holds de monedas: reservas de Mercado sobre `coin_holds`

Responsable: Ignacio Cáceres (Nacho). Cubre los cinco comandos de Mercado, el cobro en lote de
la meta colectiva (el sexto comando), la liberación por baja de cuenta, el vencimiento por TTL y
las consultas HTTP de holds.

Estado al 23/10/2026: **implementado, con tests en verde (unitarios, MySQL real y E2E contra
un broker real con Testcontainers) y prendido** (`app.holds.commands.enabled=true`, N1.1,
HU55). El flag prende los cinco comandos; el cobro en lote de la meta colectiva tiene el suyo
(`app.holds.collective.enabled`, prendido). La compra directa, la subasta y la meta colectiva
están probadas de punta a punta contra un broker real; Mercado usa hoy la compra directa y la
meta, y la subasta todavía no oferta. No hay liberación por orden: la cancelación libera por
postor (sección 6). Lo que falta, con su dueño, está en la sección 6. El PR que prende el flag (#120) se mergeó después de que Mercado
cerrara tpi-market#114 (2026-10-07, vía su #116), tomado como confirmación de sus #88, #95 y #103.
La carrera entre `createHold` y la baja de cuenta está resuelta (PR #251; ver `CLAUDE.md`,
Pendientes, "Liberación de holds de monedas por baja de cuenta").

Desde el 28/10/2026 (#352 y #405) cada hold pertenece a la organización de su cuenta: los
comandos sin `organization_id` van al DLT y una persona sin `X-Organization-Id` recibe 404. Qué
cambia para los holds: sección 12.

Entregas anteriores: la B (PR #21) dejó entidad, migración `V5` y repositorio de `coin_holds`.

Qué pasa cuando algo de la compra falla del lado de Mercado (o de un acuerdo abierto con ellos):
[catálogo de fallas de la compra](../known-purchase-failures.md).
Qué hacer cuando algo no anda en producción: [runbook de holds](../runbooks/coin-holds.md). Diagramas de
secuencia: [diagramas](diagrams/sequences_diagram.md) (compra directa, vencimiento, baja, comando repetido,
subasta, retiro de una oferta, extensión del vencimiento, cobro en lote y devolución de la meta colectiva);
clases y componentes:
[clases](diagrams/class_diagram.md) y [componentes](diagrams/components_diagram.md). Para el
Sprint 3: [propuesta de subastas](../propuestas/subastas-holds.md) y
[guía de compra real en la mesh](../runbooks/compra-real-mesh.md).

---

## 1. Qué hay

| Pieza | Archivo | Qué hace |
|---|---|---|
| `HoldTransactionService` | `services/coinholds/` + `services/impl/coinholds/HoldTransactionServiceImpl` | `createHold`, `increaseHold`, `confirmHold`, `releaseHold`. `MANDATORY`: se une a la transacción del que llama, nunca abre una propia. |
| `HoldCommandProcessor` | `services/impl/coinholds/` | Lo propio de holds (transición, respuestas, mapeo de rechazos y auditoría) sobre el `CommandReplyProcessor` de persona 8, que es dueño de las transacciones, la idempotencia y el reenvío (#93). |
| `HoldExpiryExtensionService` | `services/coinholds/` + `services/impl/coinholds/HoldExpiryExtensionServiceImpl` | `extendExpiry(courseId, orderId, newExpiresAt)`: mueve el vencimiento de todos los holds `PENDING` de una orden (HU102). `MANDATORY`, como el anterior; va en su propia clase para no agrandar `HoldTransactionServiceImpl`. |
| `HoldExpiryExtensionProcessor` | `services/impl/coinholds/` | `HOLD_EXPIRY_EXTEND_REQUESTED`: arma `HOLDS_EXPIRY_EXTENDED`, su auditoría y su métrica, y usa las mismas transacciones, idempotencia y rechazos de `HoldCommandProcessor` (`processReplying`). |
| `CollectiveChargeProcessor` | `services/impl/coinholds/` | `COLLECTIVE_PURCHASE_CONFIRM_REQUESTED` (HU103): valida el lote contra lo que listó Mercado, lo ordena por cuenta, cobra todos los aportes en una transacción (todo o nada) y responde `COLLECTIVE_PURCHASE_CONFIRMED` o `COLLECTIVE_PURCHASE_REJECTED`, con su auditoría. Las transacciones, la idempotencia y el reenvío son del `CommandReplyProcessor`. |
| `ChargedGoalFinder` | `services/impl/coinholds/` | Reconoce una meta ya cobrada que Mercado pide otra vez con otro `event_id` (HU134) y arma la confirmación del primer cobro, sin debitar nada. |
| `CollectiveChargeService` | `services/coinholds/` + `services/impl/coinholds/CollectiveChargeServiceImpl` | Cobra un aporte con `HoldTransactionService.chargeCollectiveContribution` y lee del ledger con qué `settlement` se cobró, por `CoinsLedgerLookup` (#519). Se une a la transacción del lote. |
| `CollectiveChargeListener` y `CollectiveChargeCommandParser` | `services/impl/coinholds/` | Entrada del cobro en lote sin Kafka y validación del formato del payload, igual que `HoldEventListener` y `HoldCommandParser` para los comandos sueltos. |
| `CollectiveChargeInboundHandler` | `listeners/coinholds/` | Conecta `COLLECTIVE_PURCHASE_CONFIRM_REQUESTED` de `accounting.events` con el listener, desde el despacho común. |
| `CollectiveChargeConfiguration` | `configs/` | Registra el cobro en lote solo con `app.holds.collective.enabled=true`. Necesita también `app.holds.commands.enabled=true`, porque usa `HoldTransactionService`: sin los comandos, la aplicación no arranca. |
| `HoldEventListener` | `services/impl/coinholds/` | Entrada de los comandos de `accounting.events` **sin Kafka**: `onCommand(EventEnvelope)`, al que llama `HoldCommandsInboundHandler` desde el despacho común. Valida el sobre y delega. |
| `HoldCommandParser` | `services/impl/coinholds/` | Valida el formato del payload (UUID de `orderId`/`holdId`, campos, motivos) y arma el `HoldCommand`. |
| `HoldsProperties` | `services/coinholds/` | `app.holds.direct-purchase-ttl-seconds`, obligatoria con el flag prendido. |
| `HoldTtlSettings` | `services/coinholds/` | Los tres TTL; `forOrganization` devuelve los de una organización. `HoldsProperties` (valores de fábrica) y `HoldParametersCache` la implementan. |
| `HoldParametersCache` | `services/impl/coinholds/` | Valores vigentes de `t08.holds.*` y del tope de monedas a mano (`t08.coin_grants.max_amount`, que comparte la lectura): arranca con los de fábrica y guarda por organización el efectivo que devuelve Backoffice. Los cuatro parámetros son **de organización** (el catálogo los declara con `scope = ORGANIZATION` desde `catalog_version` 5, #493): `/effective` devuelve el valor que configuró esa organización o, si no tiene uno, el de plataforma que define Backoffice. Siempre informa la organización pedida y no distingue cuál de los dos resolvió, así que una organización todavía no leída usa el valor de fábrica. Accounting no lee el valor de plataforma por separado (antes de la #451 sí lo pedía con `GET /parameters/{key}`). Valida contra las `validation_rules` del catálogo. |
| `HoldParametersRefresher` / `HoldParametersBootstrap` | `services/impl/coinholds/` | El refresher pide a Backoffice el valor efectivo de una organización (`GET /parameters/{key}/effective`, con su contexto abierto) y deja `HOLD_PARAMETER_UPDATE`. El bootstrap lee todas las claves al arrancar y cada `app.holds.parameters.refresh-delay` (5 min), para cada organización con cuentas; si una falla, saltea sus claves restantes y sigue con las demás, y si Backoffice o el Gateway no están disponibles (`UNAVAILABLE`) corta la corrida hasta la siguiente. Un token que no se pudo emitir para una organización también llega como `UNAVAILABLE`, pero es de esa sola organización: se saltea y las demás siguen. No hay una lectura global suelta porque el token de servicio es por organización. Flag `app.holds.parameters.backoffice-enabled`. |
| `CoinHoldsConfiguration` | `configs/` | Registra todo lo anterior solo con `app.holds.commands.enabled=true`. |
| DTOs | `dtos/coinholds/` | Payloads de entrada (crudos) y salida, `HoldCommand` (ya validado), enums de tipos y motivos. |
| Excepciones nuevas | `exceptions/coinholds/` | `InvalidHoldOrderTypeException`, `InvalidHoldTtlException`, `HoldCommandRejectedException`, `MalformedHoldCommandException`, `UnprocessableHoldEnvelopeException`. |

Los comandos no agregaron migraciones ni cambios en archivos de otras personas: el único
archivo compartido tocado es `application.properties` (dos líneas nuevas, aditivas). Los
endpoints de consulta (`GET /holds/{holdId}` y los holds activos de un alumno) llegaron
después: ver la sección 8.

### Agregado después de los comandos

**Liberación por baja de cuenta (PR #89).**
`AccountCoinReservationsPort.releaseForDeactivation`, el puerto que persona 1 llama al dar de
baja una cuenta, lo implementa `CoinHoldDeactivationAdapter`. Libera cada hold `PENDING` con
`ACCOUNT_DEACTIVATED`, baja `reservedBalance` en la cuenta ya bloqueada y publica un
`HOLD_RELEASED` por hold (con `correlationId` nulo). No escribe en el ledger.

Si liberó al menos un hold, deja una línea `HOLDS_RELEASED_BY_DEACTIVATION` en
`accounting.audit` con la cuenta, el motivo de la baja (`deletionReason`) y cuántos holds
liberó (`released`). Se escribe con `AuditLogger.record`, que espera al commit de la baja: si
la baja se revierte (por ejemplo, por el `CRITICAL` de `reservedBalance`), no queda línea.
Actor `SERVICE` (el `producer` de Cursos) en la desmatriculación y `SYSTEM` en el archivado.

El puerto se registra en `CoinHoldReservationsConfiguration`, **fuera** de
`app.holds.commands.enabled`: así la baja libera los holds aunque los comandos de Mercado
estén apagados. Solo necesita `CoinHoldRepository`, el outbox, un `CoinHoldEventWriter` y el
`AuditLogger`.

**Créditos de IA: hold verificable por LLM (#434, contrato B8 de Mercado y LLM).**
`HOLD_CREATE_REQUESTED` acepta dos campos opcionales, `offer_id` (texto no vacío de hasta 64
caracteres) y `credits_quantity` (entero mayor que 0). Accounting los guarda como datos opacos en
`coin_holds.offer_id` y `coin_holds.credits_quantity` (migración
`V20261102120000__coin_holds_purchase_reference.sql`, también en la tabla espejo) y nunca los
interpreta: no valida la oferta ni calcula nada con la cantidad. Se fijan al crear el hold y no
cambian. Fuera de rango es `MALFORMED_COMMAND`. `event_version` sigue en 1. Valen para cualquier
`order_type`, pero hoy solo los manda la compra de Créditos de IA (`DIRECT_PURCHASE`).

`GET /holds/{holdId}` y `GET /holds?course_id=&student_id=&order_id=` (el segundo, para un servicio
que perdió el `hold_id`, por ejemplo Mercado antes de cancelar una reserva en LLM) devuelven el
hold en cualquier estado con `organization_id`, `student_id`, `course_id`, `offer_id` y
`credits_quantity`, además de los campos de antes. Nunca el `account_id`. La búsqueda por orden
devuelve uno solo, porque `UNIQUE(account_id, order_id)`; una cuenta de otra organización responde
404 como una inexistente. LLM los llama con su identidad técnica y el scope
`accounting.account.read`, que tiene que sumar a sus `needs` en `tpi-system-compose`.

**Créditos de IA: qué hace Accounting en la compra y qué ve el alumno (2026-11-19, guía de G03 del
18/11).** La regla es "Accounting nunca maneja créditos; LLM nunca maneja monedas":
- La compra viaja como cualquier compra directa: Mercado reserva el cupo en LLM, pide el hold por
  Kafka (`HOLD_CREATE_REQUESTED` con `offer_id` y `credits_quantity`) y lo confirma. El débito es un
  `DIRECT_PURCHASE_DEBIT` con `source_reference_id` = la orden de Mercado. El hold por HTTP
  (`app.holds.http.enabled`, prendido en prod desde el 2026-11-20) acepta los mismos `offer_id` y
  `credits_quantity`; qué camino usa lo decide Mercado con `market.holds.orders.transport`
  (`kafka` por defecto fuera de `dev`).
- LLM entrega los créditos recién con el hold en `COMMITTED` (`VerifiedMarketPurchaseEvidence` de
  LLM exige ese estado para `DELIVER`): `PENDING` no autoriza la entrega.
- La compra no crea un ítem: Mercado no publica `ITEM_CONFIRMED` para `AI_CREDITS` (en su
  `develop` del 19/11, la compra directa y el cofre confirman la orden sin ese paso,
  `OrderItemProvisionServiceImpl`, `CONFIRM_DIRECTLY_AI_CREDITS`, y los despachos de subasta y de
  meta lo descartan).
- Accounting no guarda créditos, ni el nombre de la oferta, ni un saldo de créditos. El alumno ve la
  compra en Movimientos como el débito de monedas, con el nombre que el front lee de la orden de
  Mercado, y ve los créditos que tiene en un recuadro que el front lee de LLM
  (`GET /api/llm/me/ai-consumption`), igual que la XP sale de Roadmap. Si LLM no responde, el
  recuadro no aparece y el resto de la pantalla sigue igual.
- Lo prueba `AiCreditsPurchaseMySqlIntegrationTest`: con los flags de prod, la compra deja un solo
  débito, nada en el inventario, y `GET /holds` (por id y por orden) devuelve a un servicio con
  `accounting.account.read` todos los campos que exige el verificador de LLM.
- La devolución de una compra cobrada y no entregada (`PURCHASE_REFUND_REQUESTED`, #435) queda
  apagada. Pagos, conciliación y reembolsos de paquetes siguen en #505.

**Endpoints sincrónicos HTTP de compra directa y confirmación (2026-11-14).**
Mercado puede crear y confirmar holds de monedas para compras directas (`DIRECT_PURCHASE`) de forma
sincrónica sobre HTTP:
- `POST /courses/{courseId}/coin-holds`
- `POST /holds/{holdId}/confirm`

Ambos endpoints están protegidos por el scope `accounting.hold.write` (otorgado a `market-service`
en tpi-system-compose#377) y el rol `MS`, bajo el flag `app.holds.http.enabled`: apagado en el
perfil base, prendido en `dev` y en prod (`${APP_HOLDS_HTTP_ENABLED:true}`, desde el 2026-11-20,
decisión de #500). `APP_HOLDS_HTTP_ENABLED=false` en el `.env` del despliegue lo apaga sin un
build: `.tpi/platform/docker-compose.yml` pasa la variable al contenedor.

Características del flujo sincrónico:
1. Reutiliza la misma máquina de estados, bloqueos (`AccountAccessService.lockByKey`/`lockById`),
   invariantes y transacciones `READ_COMMITTED` de `CommandReplyProcessor` y `HoldCommandProcessor`.
2. El `request_id` del cuerpo actúa como `event_id` en `processed_events`. Un reintento con el mismo
   `request_id` devuelve el resultado guardado (200 OK en creación y confirmación, o el mismo rechazo de
   negocio) sin volver a ejecutar ni debitar la cuenta. Si el reintento trae otro cuerpo (otro alumno,
   curso, orden o monto en la creación; otro hold en la confirmación) responde 409
   `REQUEST_ID_CONFLICT`, como el endpoint del cofre. Un rechazo guardado no tiene el monto, así que ahí
   solo se comparan la orden y la cuenta.
3. En la ruta HTTP **NO** se publican eventos `HOLD_CREATED`, `HOLD_CONFIRMED` ni `HOLD_REJECTED` al
   outbox. En la confirmación, el evento `BALANCE_DEBITED` **SÍ** se publica al outbox mediante
   `LedgerWriteService`. Los vencimientos (`HOLD_EXPIRED`) y liberaciones originadas por Accounting no se modifican.
4. Solo se acepta `order_type: DIRECT_PURCHASE` por HTTP; cualquier otro tipo, conocido o no, es rechazado
   como `INVALID_ORDER_TYPE` (HTTP 422), igual que un `amount` no positivo (`INVALID_AMOUNT`). Las dos
   validaciones corren dentro del flujo idempotente, así que el rechazo queda registrado para el reintento.
   `amount` es decimal, como en `HOLD_CREATE_REQUESTED`: `12.50` reserva 12.50, y uno con más de 2 decimales
   o que no entra en `DECIMAL(12,2)` también es `INVALID_AMOUNT` (lo valida el hold, nunca se trunca).
   `credits_quantity` es entero y estricto, como en Kafka: un decimal o un texto es 400 antes de procesar.
   En la confirmación, un hold de otra organización responde 404 `HOLD_NOT_FOUND` antes de mirar su tipo.
5. Los rechazos de negocio se mapean al catálogo estándar de `ErrorApi` (409 para `INSUFFICIENT_BALANCE`,
   `HOLD_ALREADY_EXISTS`, `INVALID_HOLD_STATE`, `ACCOUNT_INACTIVE`; 404 para `HOLD_NOT_FOUND`,
   `ACCOUNT_NOT_FOUND`; 422 para `INVALID_AMOUNT`, `INVALID_ORDER_TYPE`, `INVALID_TTL`; 400 `MALFORMED_COMMAND`
   solo para un `settlement` desconocido). Un cuerpo ilegible o con un campo obligatorio faltante pasa por el
   handler global: 400 `VALIDATION_ERROR` con `errors` y `validation_errors` por campo, o
   `INVALID_REQUEST_BODY`.
6. La métrica `accounting.holds.commands` lleva el tag `transport` (`kafka` o `http`), para separar en el
   dashboard los pedidos de cada camino. Un `request_id` reusado con otro cuerpo no es una reentrega: cuenta
   `result=conflict` y deja la línea de auditoría `REJECTED` con `reason=REQUEST_ID_CONFLICT`, nunca
   `DUPLICATE`, para ver en Grafana si Mercado reusa ids.

Otra forma de recuperar el `hold_id`: repetir el `HOLD_CREATE_REQUESTED` con el **mismo**
`event_id` devuelve el `HOLD_CREATED` original (sección 3). Con otro `event_id` la respuesta es
`HOLD_REJECTED`/`HOLD_ALREADY_EXISTS`, sin `hold_id`.

**Reenvío de respuestas (N0.2).** Un comando repetido reenvía su respuesta guardada con
`OutboxEventPort.resend`, que rearma la fila con el mismo `eventId` (o la reinserta si la
limpieza la borró). No toca `coin_holds` ni la cuenta. Desde #93 lo hace el
`CommandReplyProcessor` común de persona 8, que reemplazó a `OutboxHoldReplyResender`,
`HoldReplyResender`, `HoldReplyChannel` y `StoredHoldReply`.

## 2. Reglas por comando

Orden de bloqueo siempre: **cuenta primero, hold después**, ambos `SELECT … FOR UPDATE`
en la misma transacción. En increase/confirm/release el `accountId` se obtiene con una
lectura sin lock del hold, se bloquea la cuenta y recién ahí se bloquea (y recarga) el hold.
Además, `CoinHoldEntity` lleva `@Version` sobre la columna `entity_version`
(`V20261017002106`, pedido de Meli en la PR #31): no reemplaza al lock pesimista, pero una
escritura sobre una copia leída sin lock falla (`ObjectOptimisticLockingFailureException`, fallo
técnico que se reintenta) en lugar de pisar un cambio confirmado. Se llama `entity_version` y no
`version` porque `coin_holds_audit` ya tiene su propia `version` (la PK del espejo).

| Comando | Validaciones, en este orden | Efecto | Éxito |
|---|---|---|---|
| `HOLD_CREATE_REQUESTED` | cuenta existe → activa → **no hay hold previo para `(accountId, orderId)` en ningún estado** → `amount > 0` → `total - reserved >= amount` → TTL | inserta `PENDING`; `reserved += amount` | `HOLD_CREATED` |
| `HOLD_INCREASE_REQUESTED` | hold existe → `AUCTION_BID` o `COLLECTIVE_PURCHASE` → `PENDING` → **no venció** (`expiresAt` no es anterior a ahora; si no, `INVALID_HOLD_STATE`) → `newTotalAmount > amount` → `total - reserved >= delta` | **setea** `amount = newTotalAmount` en la misma fila; `reserved += delta` | `HOLD_INCREASED` |
| `HOLD_CONFIRM_REQUESTED` | hold existe → no es `COLLECTIVE_PURCHASE` (`INVALID_ORDER_TYPE`) → `PENDING` → **no venció** (`expiresAt` no es anterior a ahora; si no, `INVALID_HOLD_STATE`) | `total -= amount` y `reserved -= amount` desde el mismo snapshot bloqueado, un solo `UPDATE`; `appendDebitEntry` de persona 2; `COMMITTED` | `HOLD_CONFIRMED` |
| `HOLD_RELEASE_REQUESTED` | hold existe → `PENDING` | `reserved -= amount` (`total` no se toca, sin asiento); `RELEASED` + `releaseReason` | `HOLD_RELEASED` |
| `HOLD_EXPIRY_EXTEND_REQUESTED` | `newExpiresAt` (truncada a microsegundos) futura y a no más del tope de `now` → solo holds `AUCTION_BID` o `COLLECTIVE_PURCHASE` → ningún hold `PENDING` sin vencer de la orden vence después de `newExpiresAt` | `expiresAt = newExpiresAt` en todos esos holds; saldos y ledger sin cambios | `HOLDS_EXPIRY_EXTENDED` |
| `COLLECTIVE_PURCHASE_CONFIRM_REQUESTED` | ¿es el mismo lote de una meta ya cobrada? (si sí, responde la confirmación original) → no más de `app.holds.collective.max-batch-size` aportes (`BATCH_TOO_LARGE`) → cada aporte existe, es `COLLECTIVE_PURCHASE` de esa orden, está `PENDING` y no venció → los montos suman `expected_total_amount` (`HOLD_SET_MISMATCH` si algo no se cumple) | por cada aporte, en orden de cuenta: `total -= amount`, `reserved -= amount`, débito según `settlement` y `COMMITTED`. Todo en una transacción | `COLLECTIVE_PURCHASE_CONFIRMED` |

- **TTL.** `AUCTION_BID` y `COLLECTIVE_PURCHASE`: `expiresAt = now + ttlSeconds` recibido (falta, ≤ 0,
  mayor al tope o fuera de rango → `INVALID_TTL`). `DIRECT_PURCHASE`: `now +
  app.holds.direct-purchase-ttl-seconds`; un `ttlSeconds` recibido se ignora (el modelo dice que
  debe omitirse), regla de `HoldOrderType.accountingDecidesTtl`. `CASINO_BUY_IN` es un tipo heredado que ya no se crea (ver más abajo). **Tope, por tipo y por organización:** `t08.holds.auction_max_ttl_seconds` para
  `AUCTION_BID` (de fábrica `app.holds.auction-max-ttl-seconds=1382400`, 16 días, decidido en #278; el
  catálogo admite hasta 2592000) y `t08.holds.collective_max_ttl_seconds` para `COLLECTIVE_PURCHASE`
  (de fábrica `app.holds.collective-max-ttl-seconds=5443200`, 63 días, #310: una meta dura hasta dos
  meses; el catálogo admite hasta 7776000). Lo mismo vale para el TTL de la compra directa
  (`t08.holds.direct_purchase_ttl_seconds`). Backoffice fija el valor por organización y
  `HoldParametersCache` lo guarda: el valor de fábrica solo se usa hasta leerlo. Los de fábrica son
  obligatorios y los topes valen al crear y al extender.
- **confirm:** `amount` y `orderType` salen **solo** del hold persistido; cualquier campo
  extra que mande Mercado se ignora. `DIRECT_PURCHASE → DIRECT_PURCHASE_DEBIT`,
  `AUCTION_BID → AUCTION_WIN_DEBIT`. Mercado puede mandar `settlement` (`AUCTION_WON` o `AUCTION_LOST`, #453):
  con `AUCTION_LOST` (oferta perdedora de una subasta donde pagan las perdedoras) el asiento es
  `AUCTION_LOSING_BID_DEBIT`, con el mismo monto y el mismo flujo. Un valor que no es exacto es
  `MALFORMED_COMMAND`, y un `settlement` sobre un hold que no es `AUCTION_BID`, `INVALID_ORDER_TYPE`. La cuenta se guarda (`saveLocked`, flush) **antes** de
  llamar a `appendDebitEntry`, que lee el saldo ya descontado de la misma fila bloqueada.
  `COLLECTIVE_PURCHASE` se rechaza con `INVALID_ORDER_TYPE` sin escribir nada: la meta
  colectiva se cobra en lote (`COLLECTIVE_PURCHASE_CONFIRM_REQUESTED`, HU103), por
  `chargeCollectiveContribution`, y su tipo de débito sale del `settlement`
  (`CollectiveSettlement.toDebitType()`), no del tipo de orden.
- **release:** acepta de Mercado `AUCTION_LOST`, `AUCTION_CANCELLED`, `AUCTION_BID_WITHDRAWN`
  (retiro sin reingreso: un create posterior de la misma subasta da `HOLD_ALREADY_EXISTS`),
  `PURCHASE_NOT_COMPLETED` y los tres de la meta colectiva (`COLLECTIVE_GOAL_NOT_REACHED`,
  `COLLECTIVE_CANCELLED`, `COLLECTIVE_LATE_CONTRIBUTION`, #308), sin controlar que el motivo
  corresponda al tipo de orden. `TTL_EXPIRED` o `ACCOUNT_DEACTIVATED` desde Mercado es una
  inconsistencia de contrato →
  `MALFORMED_COMMAND`. La restricción vive en `HoldCommandParser` (`MARKET_RELEASE_REASONS`):
  el servicio no filtra el motivo. El job de vencimiento no pasa por acá: libera con
  `TTL_EXPIRED` directo sobre el hold (`CoinHoldExpirationServiceImpl`). La baja de cuenta **no** usa `HoldTransactionService`,
  que solo existe con `app.holds.commands.enabled=true`: libera los holds con su propio
  adaptador (ver "Liberación por baja de cuenta").
- **Entrada al casino (`CASINO_BUY_IN`, #503): heredado, el casino de Mercado se retiró.** Un
  `HOLD_CREATE_REQUESTED` con este `order_type` ya no crea nada: se rechaza con `INVALID_ORDER_TYPE`, como un tipo no
  soportado (`HoldTransactionServiceImpl.createHold`, antes de bloquear la cuenta). El valor sigue en `HoldOrderType`
  y en el `ENUM` de `coin_holds` solo para leer los holds ya escritos: un hold `CASINO_BUY_IN` `PENDING` se puede
  liberar (`HOLD_RELEASE_REQUESTED`), vence y se libera por baja de cuenta como cualquiera, pero ya no se confirma
  (`INVALID_ORDER_TYPE`: no hay débito `CASINO_BUY_IN_DEBIT` que escribir) ni admite increase, extensión de
  vencimiento, `settlement`, devolución ni la vía HTTP. Los asientos `CASINO_BUY_IN_DEBIT` y `CASINO_PAYOUT_CREDIT` ya
  escritos se siguen leyendo (`coins-reference.md`, sección 15).
- **Extensión de vencimiento (HU102):** actúa sobre una orden, no sobre un hold, y solo sobre holds
  `AUCTION_BID` y `COLLECTIVE_PURCHASE`: los de compra directa quedan afuera (ni se bloquean),
  porque su TTL lo fija Accounting y Mercado no puede estirarlo. `newExpiresAt` se trunca a
  microsegundos (la precisión de `DATETIME(6)`, así un pedido repetido sigue siendo un no-op) y no
  puede quedar a más del tope vigente del tipo de hold desde ahora (de fábrica, 16 días para una subasta, 63 para una
  meta colectiva; `INVALID_TTL`). Antes de bloquear se controla contra el tope más grande, y con los
  holds ya bloqueados, cada uno contra el de su tipo. Busca los holds `PENDING` de
  `(courseId, orderId)`, bloquea cada cuenta una vez y después cada hold, y **recién con los locks
  tomados** vuelve a leer el reloj: se queda con los que siguen `PENDING` y sin vencer en ese
  momento, así uno que venció mientras se esperaba un lock no se revive (es del job). Valida todos antes de cambiar alguno: si uno solo se acortaría, se rechaza la orden
  entera con `INVALID_TTL` y no cambia nada. Una fecha igual a la actual se acepta (repetir el
  pedido no cambia nada). Sin holds para extender no es un rechazo: responde con la lista vacía.
  La respuesta va con key `courseId:orderId`, no `studentId:courseId`, porque los holds son de
  varios alumnos: la misma key que la meta colectiva (hasta la 2.3.0 del AsyncAPI era el
  `orderId` solo; tpi-notifications#222).
- **Cobro en lote de la meta colectiva (HU103).** Un aporte de una meta nunca se confirma suelto:
  el único camino es este comando, que trae `order_id`, `course_id`, `expected_hold_ids`,
  `expected_total_amount` y `settlement`. Es **todo o nada**: si un aporte falla, la transacción
  vuelve atrás entera y no se cobra a nadie.
  - **Formato** (`CollectiveChargeCommandParser`): `order_id` UUID, `course_id` de hasta 36
    caracteres, `expected_hold_ids` no vacía, con UUIDs y sin repetidos (también en otra
    capitalización, que se cobraría dos veces), `expected_total_amount` positivo y `settlement`
    exacto `GOAL_REACHED` o `GOAL_FORFEITED`, sin valor por defecto. Si algo falla responde
    `COLLECTIVE_PURCHASE_REJECTED/MALFORMED_COMMAND`, con `order_id` nulo y la key armada con el
    `event_id`. Un sobre nulo, sin `event_id` UUID o sin `producer` (o con uno de más de 60
    caracteres) va al DLT, como en los otros comandos.
  - **Débito.** Lo decide el `settlement`, no el tipo de orden: `GOAL_REACHED` →
    `COLLECTIVE_PURCHASE_DEBIT` y `GOAL_FORFEITED` → `COLLECTIVE_FORFEIT_DEBIT` (la meta falló y el
    profesor configuró que las monedas se pierden). Si las monedas se devuelven, Mercado no manda
    este comando: libera cada aporte con `HOLD_RELEASE_REQUESTED` y `COLLECTIVE_GOAL_NOT_REACHED`.
  - **Orden de los locks.** Cada aporte bloquea su cuenta, así que dos lotes que tomaran los locks
    en otro orden se trabarían. Primero se leen los aportes sin lock, se validan y se ordenan por
    cuenta y por id; recién ahí se cobran. Esa lectura sirve solo para rechazar limpio: la regla
    la vuelve a controlar `chargeCollectiveContribution`, con el hold bloqueado. Si un aporte
    cambió en el medio, el lote se rechaza con `HOLD_SET_MISMATCH`. Al final se controla de nuevo
    que lo cobrado sume lo que esperaba Mercado.
  - **Meta ya cobrada (HU134, opción B de Mercado, issue 311).** El mismo lote (los mismos aportes
    `COMMITTED`, el mismo total y el mismo `settlement`) con otro `event_id` recibe la
    confirmación del primer cobro, con un `event_id` nuevo y el `correlation_id` de este comando,
    sin debitar nada otra vez. El `settlement` se lee del tipo de débito del ledger, porque el
    hold no lo guarda. Un lote distinto del primero es `HOLD_SET_MISMATCH`. Si dos lotes de la
    misma meta corren a la vez, el que pierde encuentra los aportes cobrados y responde la
    confirmación en lugar del rechazo. Con el mismo `event_id`, el `CommandReplyProcessor`
    reenvía la respuesta guardada, como en los otros comandos.
  - **Respuestas.** `COLLECTIVE_PURCHASE_CONFIRMED` trae los `hold_ids` en el orden en que se
    cobraron y el total debitado. `COLLECTIVE_PURCHASE_REJECTED` es un evento propio y no un
    `HOLD_REJECTED`, porque el rechazo es de la meta y no de un aporte: no lleva `holdId` y trae
    el `order_id` en el payload. Las dos van con key `courseId:orderId`.
  - **Saldo negativo.** Si un aporte rompe `totalBalance >= reservedBalance`, se responde como en
    el confirm suelto: `COLLECTIVE_PURCHASE_REJECTED/INSUFFICIENT_BALANCE`, con una línea
    `CRITICAL` (`TOTAL_BALANCE_BELOW_RESERVED`) que nombra el aporte, y no se cobra a nadie.
- **Invariante `reservedBalance`.** Si al confirmar o liberar `reserved - amount` diera
  negativo, se loguea como `CRITICAL` y se corta con `IllegalStateException` (fallo técnico,
  sin clamp).
- **Invariante de saldo rota (`NegativeBalanceDebitException`).** Puede salir en create, increase
  y confirm: `CoinHoldReserves.requireWithinTotal` corta los tres si `reservedBalance` ya supera a
  `totalBalance` (desde B12), y confirm también corta si el débito deja el saldo negativo. Se sigue
  respondiendo `HOLD_REJECTED/INSUFFICIENT_BALANCE` y un hold existente queda como estaba, pero
  además se loguea en `accounting.audit` con nivel ERROR y `result=CRITICAL` (motivo
  `TOTAL_BALANCE_BELOW_RESERVED`): reservar nunca pasa del saldo disponible y confirm solo descuenta
  monedas ya reservadas, así que esto significa que `totalBalance >= reservedBalance` ya estaba roto
  antes del comando. No es un rechazo de negocio esperable (pedido de Bruno en la review de la PR #31).

**Limitaciones conocidas (review de Bruno, PR #31), solo documentadas:**

- **`ttlSeconds` se ignora sin aviso en `DIRECT_PURCHASE`.** Si Mercado lo manda igual, no se
  rechaza ni se loguea: se usa el TTL vigente de la organización (`t08.holds.direct_purchase_ttl_seconds`).

## 3. Transacciones, idempotencia y rechazo

Las dos transacciones las abre `CommandReplyProcessor` (persona 8, #93). Si quien llama ya
tiene una transacción abierta, falla de entrada sin escribir nada
(`IllegalTransactionStateException`): dentro de una transacción ajena el rechazo se uniría a un
intento marcado rollback-only y se perdería. Lo fija
`aCommandInsideTheCallersTransactionIsRefusedBeforeWritingAnything`. Antes de #93 se abrían con
`PROPAGATION_REQUIRES_NEW`; el despacho común nunca llama con una transacción abierta.

**Intento (una transacción):** `registerIfAbsent(eventId)` → transición del hold y saldo
(+ asiento en confirm) → fila de outbox → `saveResultPayload` → commit.

**Rechazo de negocio:** la excepción de dominio se traduce a `HoldCommandRejectedException`,
la transacción del intento **se revierte entera** (hold, saldo, asiento y registro de
idempotencia). Después, en una **transacción nueva**: `registerIfAbsent` → `HOLD_REJECTED`
al outbox → `saveResultPayload` → commit. Es un resultado terminal: no se reintenta.
Es el punto 4 del documento de persona 8, implementado del lado de holds sin tocar sus archivos.

**Comando repetido** (`registerIfAbsent` devuelve 0, en el intento o en la transacción de
rechazo): `findResultPayload` → `OutboxEventPort.resend(...)`, desde `CommandReplyProcessor`. No toca `coin_holds` ni la cuenta.

**Fallo técnico** (cualquier otra excepción): se propaga, rollback completo, el transporte reintenta.

**Auditoría.** Cada resultado (aplicado, rechazado, reenviado) deja una línea en el logger
`accounting.audit`, escrita con `AuditLogger` después del commit (`docs/observability/audit.md`).
La acción es `HOLD_CREATE`, `HOLD_INCREASE`, `HOLD_CONFIRM` o `HOLD_RELEASE` y el actor es el
`producer` del comando. En un comando aplicado: `eventId` del comando, `holdId` (`reference`),
`accountId`, el `eventType` de la respuesta, `orderId`, monto y estado. `traceparent`/`X-Request-Id` los agrega el patrón de log desde el MDC.

> Desde la PR #103 el backend es Log4j2: `ar.edu.utn.frc.tup.p4` también está en INFO y el patrón
> imprime `traceId`, `spanId` y `requestId`. La línea de auditoría lleva su nivel y la marca `AUDIT`
> (el `CRITICAL:` de arriba sale como `ERROR AUDIT`). Ver `docs/observability/logs.md`.

**Hora de los eventos.** `updatedAt` (`HOLD_INCREASED`) y `releasedAt` (`HOLD_RELEASED`) salen
del mismo `Clock` que usa `HoldTransactionService` para `expiresAt`: `CoinHoldsConfiguration`
crea uno solo y lo comparte.

**Mapeo de excepciones.** Se busca con `isInstance`, no por clase exacta. Hoy las 10
excepciones mapeadas son `final`, así que no hay subclases posibles; queda cubierto si alguna
deja de serlo.

`result_payload` guarda la respuesta **con el `eventId` con el que se publicó**
(`StoredCommandReply`: eventId, eventType, aggregateType, aggregateId, partitionKey, payload),
que es lo que pide la propuesta de reenvío de persona 8.

| Excepción de dominio | `reason` |
|---|---|
| `AccountNotFoundException` | `ACCOUNT_NOT_FOUND` |
| `AccountInactiveException` | `ACCOUNT_INACTIVE` |
| `HoldAlreadyExistsException` | `HOLD_ALREADY_EXISTS` |
| `HoldNotFoundException` | `HOLD_NOT_FOUND` |
| `InvalidHoldStateException` | `INVALID_HOLD_STATE` |
| `InsufficientBalanceException` | `INSUFFICIENT_BALANCE` |
| `NegativeBalanceDebitException` (persona 2) | `INSUFFICIENT_BALANCE` |
| `InvalidAmountException` | `INVALID_AMOUNT` |
| `InvalidHoldOrderTypeException` | `INVALID_ORDER_TYPE` |
| `InvalidHoldTtlException` | `INVALID_TTL` |
| formato (listener) | `MALFORMED_COMMAND` |

`ACCOUNT_INACTIVE`, `INVALID_ORDER_TYPE`, `INVALID_TTL` y `MALFORMED_COMMAND` estaban en el contrato
(el AsyncAPI los lista desde el 2026-09-27) pero sujetos a confirmación de Mercado: se implementaron
para no dejar esos casos como fallo técnico reintentado sin fin. Mercado confirmó los diez motivos
de `HOLD_REJECTED` en tpi-market#200 (2026-10-18). Los tres del cobro en lote, `HOLD_SET_MISMATCH`,
`BATCH_TOO_LARGE` y `TECHNICAL_FAILURE`, siguen pendientes de su confirmación (sección 6).

`TECHNICAL_FAILURE` solo sale en `COLLECTIVE_PURCHASE_REJECTED`, cuando el lote agota los reintentos
por una falla técnica y el mensaje ya está en el DLT (`CollectiveChargeInboundHandler.onRetriesExhausted`).
El `message` es un texto fijo, sin la causa. Nada se cobró, porque el lote es una sola transacción. Si un
intento anterior sí llegó a confirmar, se reenvía esa confirmación y no el rechazo. El comando queda
registrado con esa respuesta, así que Mercado lo vuelve a pedir con otro `event_id`. Si la base sigue
caída no hay respuesta posible: queda un log de error y el mensaje en el DLT. Los comandos de un solo
hold todavía no contestan en este caso.

`INVALID_AMOUNT` **no** es nuevo: es la regla ya establecida en `accounting-modelo.md` (tabla de
excepciones de `HoldTransactionService`, `InvalidAmountException`: `amount <= 0` al crear, o
`nuevoMontoTotal <= hold.amount` al incrementar).

## 4. Formato del comando (listener)

| Situación | Resultado |
|---|---|
| `eventType` que no es uno de los 5 comandos | El despacho común no tiene handler: lo ignora y confirma el offset (no llega a `onCommand`) |
| `eventId` sin formato UUID (no entra en `processed_events.event_id CHAR(36)`) | `MalformedInboundEventException` en el despacho → **DLT sin reintentos** |
| `producer` vacío | `MalformedInboundEventException` en el despacho → **DLT sin reintentos** |
| `producer` de más de 60 caracteres (no entra en `processed_events.source_service VARCHAR(60)`) | `MalformedInboundEventException` en el despacho → **DLT sin reintentos** |
| payload ausente o que no es un objeto JSON | `MalformedInboundEventException` en el despacho → **DLT sin reintentos** |
| `organization_id` ausente (ni header ni campo del sobre), que no es UUID, o header y sobre distintos | `MalformedInboundEventException` en el despacho, antes de la idempotencia → **DLT sin reintentos**, sin `HOLD_REJECTED` (sección 12) |
| payload con formato inválido (campo faltante, id sin UUID, motivo no admitido) | `HOLD_REJECTED/MALFORMED_COMMAND` |
| `orderId` sin formato UUID (8-4-4-4-12) | `HOLD_REJECTED/MALFORMED_COMMAND` |
| `holdId` sin formato UUID | `HOLD_REJECTED/MALFORMED_COMMAND` |
| `studentId`/`courseId` vacío o > 36, `orderType` desconocido, falta `amount`/`newTotalAmount` | `HOLD_REJECTED/MALFORMED_COMMAND` |
| `releaseReason` que Mercado no puede mandar | `HOLD_REJECTED/MALFORMED_COMMAND` |
| extensión sin `courseId` válido, sin `newExpiresAt` o con una fecha que no es ISO-8601 | `HOLD_REJECTED/MALFORMED_COMMAND` |

`orderId` se valida como UUID porque `accounting-modelo.md` (tabla `coin_holds`) lo define así;
en Java sigue siendo `String`, igual que todo id externo.

**`aggregate_id` y `partition_key` del rechazo** (`aggregate_id` es `CHAR(36)`, nunca recibe
un id mal formado):

| Comando | `aggregate_id` | `partition_key` |
|---|---|---|
| create con `orderId` válido | `orderId` | `studentId:courseId` (o `eventId` si esos no son válidos) |
| create con `orderId` inválido | `eventId` del comando | ídem |
| extensión con `orderId` y `courseId` válidos | `orderId` | `courseId:orderId` |
| extensión con `orderId` válido y `courseId` inválido | `orderId` | `orderId` |
| extensión con `orderId` inválido | `eventId` del comando | `eventId` del comando |
| increase/confirm/release con `holdId` válido | `holdId` | `studentId:courseId` del hold si existe; si no, `holdId` |
| `holdId` inválido o payload ilegible | `eventId` del comando | `eventId` del comando |

## 5. Contratos que quedaron definidos

### Con Mercado (`accounting.events` en los dos sentidos, `aggregateType = COIN_HOLD`)

- Payloads de `HOLD_CREATED`, `HOLD_CONFIRMED`, `HOLD_RELEASED`, `HOLD_REJECTED`: **los del
  modelo**, sin campos agregados. `correlationId` = `eventId` del comando.
- `HOLD_INCREASED`: el modelo nombra el evento pero no sus campos. Lleva correlationId, holdId,
  studentId, courseId, orderId, orderType, amount (el total nuevo, no la diferencia), status,
  expiresAt y updatedAt; `expires_at` y `updated_at` son opcionales en el AsyncAPI (no están en
  `required`), como señaló Mercado. Mercado lo confirmó en tpi-market#200 (2026-10-18).
- `HOLD_REJECTED` de un create: `holdId = null`; Mercado correlaciona por `correlationId`.
- **Lista completa de motivos que Mercado puede recibir en `HOLD_REJECTED`:**

  | `reason` | Cuándo | Origen |
  |---|---|---|
  | `ACCOUNT_NOT_FOUND` | create sin cuenta para `(studentId, courseId)` | Contrato publicado |
  | `HOLD_NOT_FOUND` | increase/confirm/release con un `holdId` inexistente | Contrato publicado (modelo, tabla "HOLD_REJECTED vs HOLD_RELEASED"; resumen en la sección 10) |
  | `HOLD_ALREADY_EXISTS` | create sobre una orden que ya tiene hold, en cualquier estado | Contrato publicado |
  | `INVALID_HOLD_STATE` | increase/confirm/release sobre un hold que no está `PENDING`; increase o confirm sobre un hold `PENDING` ya vencido (HU103) | Contrato publicado |
  | `INSUFFICIENT_BALANCE` | create/increase sin saldo disponible; confirm con saldo resultante negativo | Contrato publicado |
  | `INVALID_AMOUNT` | `amount <= 0` al crear; `newTotalAmount <= amount` al incrementar | Regla del modelo (`InvalidAmountException`) |
  | `ACCOUNT_INACTIVE` | create sobre una cuenta inactiva | Confirmado por Mercado (tpi-market#200, 2026-10-18) |
  | `INVALID_ORDER_TYPE` | increase sobre una compra directa; confirm suelto de un aporte `COLLECTIVE_PURCHASE` (se cobra solo en lote) | Confirmado por Mercado (tpi-market#200, 2026-10-18) |
  | `INVALID_TTL` | subasta sin `ttlSeconds` positivo; extensión con una fecha pasada o que acortaría algún hold de la orden | Confirmado por Mercado (tpi-market#200, 2026-10-18) |
  | `MALFORMED_COMMAND` | campo faltante, id sin formato UUID, `releaseReason` no admitido | Confirmado por Mercado (tpi-market#200, 2026-10-18) |
- Una orden tiene un único hold para siempre: un segundo create para el mismo `orderId`,
  aunque el anterior esté `RELEASED` o `COMMITTED`, es `HOLD_ALREADY_EXISTS`.

### Con persona 1

Se usa su `AccountAccessService` real (`lockByKey`, `lockById`, `saveLocked`) y las
operaciones de dominio de `StudentAccount` (`reserveBalance`, `releaseReservedBalance`,
`chargeReservedBalance`), que controlan que lo reservado nunca supere al total. La cuenta no
tiene setters desde la #517 (`AccountStateArchTest`).

### Con persona 2 — política del apartado 17 bis

- `appendDebitEntry(accountId, magnitude, CoinDebitType, orderId, description)` se invoca con
  el saldo **ya descontado** y la cuenta ya bloqueada (persona 2 vuelve a pedir el lock por su
  puerto, que en la misma transacción no re-bloquea ni refresca).
- Si lanza `NegativeBalanceDebitException`: no es fallo técnico. Rollback completo del intento,
  `HOLD_REJECTED/INSUFFICIENT_BALANCE`, el hold queda `PENDING` (lo resuelve Mercado o el TTL).
- **Estado:** la excepción y su contrato están **implementados** por persona 2 (su doc dice
  "la maneja Persona 4"). El lado de reversión del 17 bis (`REVERSAL_BLOCKED_BY_PENDING_HOLDS`)
  está **aprobado** (decisión 24/09, PR #14, en CLAUDE.md). La política de confirm descrita arriba
  es **propuesta de persona 4**, implementada; falta el visto bueno explícito de persona 2.
  Con la reversión ya bloqueada, este caso solo aparece ante un estado inconsistente.

### Con persona 8

- Se usan sus `ProcessedEventRepository` y `OutboxEventPort` reales.
- `StoredCommandReply` es la forma concreta de su propuesta de reenvío (respuesta + eventId).
- El transporte es el despacho común (`HoldCommandsInboundHandler`): entrega `EventEnvelope`
  con el payload como JSON crudo y confirma el offset solo cuando `onCommand` vuelve. Un sobre
  mal formado no llega al listener (`MalformedInboundEventException` → DLT sin reintentos).
  Cualquier excepción de `onCommand`, incluida `UnprocessableHoldEnvelopeException`, se
  reintenta 3 veces y después va al DLT.

## 6. Pendientes de integración

El código de holds de Accounting está completo para la compra directa, la subasta y la meta
colectiva. Lo que queda, con su dueño, al 2026-11-07:

| Dueño | Qué falta | Dónde |
|---|---|---|
| Accounting (persona 4) | Probar en la mesh la compra directa y la meta colectiva con Mercado real (HU104 T06); la subasta, cuando Mercado oferte | HU104 T06 en Taiga; `docs/runbooks/compra-real-mesh.md` |
| Accounting (persona 4) | Que Mercado confirme `HOLD_SET_MISMATCH`, `BATCH_TOO_LARGE` y `TECHNICAL_FAILURE`, los tres motivos del cobro en lote (`COLLECTIVE_PURCHASE_REJECTED`) | AsyncAPI, `HoldRejectionReason`; tpi-market#200 |
| Persona 2 | El visto bueno explícito de la política de confirm con saldo negativo (sección 5, "Con persona 2"). Es una aprobación interna, no una integración: el código está | — |
| Mercado | Ofertar en una subasta (su #8412) y liquidarla: confirmar el débito del ganador, liberar a los perdedores y acreditar el ítem. El cierre y la evaluación del ganador ya están (tpi-market#262 y #277) | `docs/propuestas/subastas-holds.md`, sección 8 |
| Mercado | Implementar el retiro de una oferta (`AUCTION_BID_WITHDRAWN`, su DEC-032). Accounting ya lo acepta | tpi-market#200 |
| Mercado | Mandar los comandos con key `studentId:courseId` | `subastas-holds.md`, sección 8; tpi-market#200, sin respuesta |
| Mercado | Decidir qué hace si al cerrar la subasta el hold del ganador ya venció o se liberó (la extensión no lo recupera) | tpi-market#200, pregunta del 2026-10-22, sin respuesta |
| Mercado | Llamar a `GET /holds/...` con su token de servicio de la organización, para que el Gateway escriba `X-Organization-Id`: sin el header la respuesta es 403 `organization-required` (P9, desde el 2026-10-30). Si además manda `?organization_id=`, tiene que coincidir. Confirmarlo en la prueba de la mesh | sección 12 |
| Accounting (persona 4) | Probar con un test que un increase/confirm/release de un hold de otra organización responde `ACCOUNT_NOT_FOUND` y no toca nada (hoy solo está leído del código) | sección 12 |
| Accounting (persona 4) | En la prueba de la mesh (HU104 T06), confirmar que los comandos de Mercado llegan con `organization_id`: sin él van al DLT y Mercado no recibe respuesta | sección 12 |

Ya resuelto (antes figuraba en esta tabla):

- **Mercado:** confirmó los diez motivos de `HOLD_REJECTED` (entre ellos `ACCOUNT_INACTIVE`,
  `INVALID_ORDER_TYPE`, `INVALID_TTL` y `MALFORMED_COMMAND`, que estaban en el contrato sujetos a
  confirmación, secciones 3 y 5) y el payload de `HOLD_INCREASED`, en tpi-market#200 (2026-10-18).
  No alcanza a los dos del cobro en lote (tabla de arriba).
- **Persona 4 (`@Version`):** `CoinHoldEntity` lleva `@Version` sobre `entity_version`, agregada en
  `coin_holds` y `coin_holds_audit` por `V20261017002106__add_version_to_coin_holds.sql` (ver la
  sección 2).
- **Persona 4 (`releaseHoldsByOrder`):** no hace falta y no existe en el código. Con Mercado se acordó
  que la cancelación de una subasta libera con un `HOLD_RELEASE_REQUESTED` por postor
  (`docs/propuestas/subastas-holds.md`, punto 6); Mercado lo implementó así en tpi-market#261 (DEC-014,
  mergeada el 2026-10-21). La meta colectiva hace lo mismo con cada aporte.

- **Persona 4 (limpieza, H8):** el cálculo de `reservedBalance` sin el hold, con su `CRITICAL`
  sin recortar, vive en un solo lugar. Desde #517 es la cuenta (`StudentAccount.reserveBalance`,
  `releaseReservedBalance` y `chargeReservedBalance`), que usan `HoldTransactionServiceImpl`,
  `CoinHoldDeactivationAdapter` y `CoinHoldExpirationServiceImpl` a través de `CoinHoldReserves`
  (`release` y `charge`), que además de `requireWithinTotal` suma una línea ERROR con el id del hold
  cuando la cuenta lo rechaza. El `CRITICAL` lo cuenta `accounting.logs.critical` con `domain=accounts`.

- **Persona 2:** `CoinsAccountPort` tiene bean real (`AccountAccessCoinsAccountAdapter`,
  `@Component` sin condición; el outbox es el común, `OutboxEventPort`, desde la #519) y `app.coins.writer.enabled=true` está por defecto, así que `LedgerWriteService`
  existe.
- **Persona 8 (D1/D2):** el transporte es el despacho común. `HoldCommandsInboundHandler`
  atiende los cinco comandos en `accounting.events` (con `app.holds.commands.enabled=true`,
  prendido desde el 05/10, y además `accounting.messaging.consumers-enabled=true`, que prende
  el listener común: apagado en el repo, prendido en la plataforma) y se los pasa a
  `HoldEventListener.onCommand`; no hace falta un `@KafkaListener` propio sobre
  `accounting.holds.commands`.
- **Persona 8 (D2):** el reenvío lo hace `CommandReplyProcessor` (#93; antes `OutboxHoldReplyResender`, #102).
- **Persona 4 (N0.4):** el vencimiento por TTL (`TTL_EXPIRED`/`HOLD_EXPIRED`) lo hace
  `CoinHoldExpirationScheduler` (ver "Vencimiento por TTL").
- **Persona 4 (N1.1):** `HOLD_EXPIRED` ya se prueba contra un broker
  (`HoldCommandsKafkaIntegrationTest`) y figura `implemented` en el AsyncAPI.

Con `app.holds.commands.enabled=true` y `app.coins.writer.enabled=false` (sin
`LedgerWriteService`) o sin
`app.holds.direct-purchase-ttl-seconds`, la aplicación **no arranca** (a propósito: nada se
simula en producción con un doble).

### Vencimiento por TTL

`CoinHoldExpirationScheduler` corre cada `app.holds.expiration-delay` ms (45 000 por defecto)
y se prende con `app.holds.expiration.enabled`, registrado en
`CoinHoldExpirationConfiguration`, **fuera** de `app.holds.commands.enabled`. Está en `true`
en `application.properties` y no depende de los comandos: si alguna vez se apagan, no hay
holds nuevos y la corrida no encuentra nada.

- Lee un lote de ids (`findExpiredPendingIds`, `app.holds.expiration-batch-size`, 100 por
  defecto) y vence cada hold en su propia transacción (`REQUIRES_NEW`, READ COMMITTED). Un
  hold que falla se loguea y se reintenta en la corrida siguiente, sin cortar el lote; si
  falla el lote entero sale un WARN de saturación. Cada corrida lleva su propio `requestId`.
- `CoinHoldExpirationServiceImpl.expireHold`: primero bloquea la cuenta y después el hold. Si
  el hold ya no está `PENDING` o todavía no venció (un confirm o un release ganó el lock), no
  hace nada. Si no, lo pasa a `RELEASED` con `TTL_EXPIRED`, baja `reservedBalance` (si no
  alcanza: `CRITICAL` y excepción, nunca se recorta) y escribe `HOLD_EXPIRED` en el outbox.
  No escribe en el ledger. Deja una línea `HOLD_EXPIRE` en `accounting.audit` (actor `SYSTEM`,
  la cuenta, el hold, la orden y el monto), que sale con el commit de ese hold.
- `HOLD_EXPIRED` (`HoldExpiredPayload`) no lleva `correlationId` y trae `expiresAt` (cuándo
  debía vencer) y `expiredAt` (cuándo lo liberó el job).
- **Ventana hasta la próxima corrida (~45 s).** Entre `expiresAt` y la corrida siguiente el
  hold sigue `PENDING` y `GET /holds/{holdId}` lo muestra así. Un `HOLD_INCREASE_REQUESTED` o un
  `HOLD_CONFIRM_REQUESTED` **no** lo procesan (HU103): `increaseHold` y `confirmHold` usan la misma
  regla que el job (`isExpiredAt`) y responden `HOLD_REJECTED/INVALID_HOLD_STATE` con el mensaje
  "Coin hold already expired" (`HoldExpiredException`, subclase de `InvalidHoldStateException`),
  sin tocar saldos ni el ledger. El hold lo libera igual el job, con `HOLD_EXPIRED`. Un hold que
  vence exactamente en el instante del confirm todavía se cobra, como para el job. Lo prueban
  `CoinHoldConfirmExpirationRaceMySqlIntegrationTest` (confirm y job a la vez: nunca hay débito)
  y `aConfirmOfAnExpiredHoldIsRejectedBeforeTheJobReleasesIt` contra el broker.

## 7. Tests

| Test | Tipo | Cubre |
|---|---|---|
| `HoldTransactionServiceImplTest` | unitario | reglas de los 4 métodos, orden de locks, TTL, hold previo en cualquier estado, invariante de reservas |
| `HoldCommandProcessorTest` | unitario | transacciones (commit/rollback), rechazo en transacción nueva, reenvío, fallo técnico, mapeo de motivos, hora de `updatedAt`/`releasedAt` desde el `Clock` inyectado, línea de auditoría con sus datos, la métrica `accounting.holds.commands` con el mismo resultado que la auditoría, log `CRITICAL` ante saldo negativo en confirm (y no ante un rechazo común) |
| `HoldEventListenerTest` | unitario | formato, `orderId`/`holdId` sin UUID → rechazo limpio, motivos de release, DLT |
| `HoldsPropertiesTest` | contexto mínimo | sin TTL o con TTL ≤ 0 la app no arranca |
| `HoldCommandsMySqlIntegrationTest` | MySQL 8 real | flujo completo con persona 1, 2 y 8 reales y el `CommandReplyProcessor` real, sin dobles; reentrega con la fila ya publicada (se rearma) y con la fila purgada (se reinserta), con el mismo `eventId` y sin tocar hold, saldos ni ledger; reentrega de un comando rechazado y de uno mal formado, que reenvían el mismo `HOLD_REJECTED` sin cambiar nada (#166); un comando dentro de una transacción de quien llama se rechaza sin escribir nada; rollback de confirm ante saldo negativo; `orderId` mal formado sin error de persistencia; confirm de un hold ya vencido por el job → `INVALID_HOLD_STATE` |
| `HoldCommandsKafkaIntegrationTest` | Kafka + MySQL 8 reales | compra directa de punta a punta (HU55): los comandos se publican en `accounting.events` como lo hace Mercado, pasan por el listener común y el despacho, y cada respuesta se lee del broker después del relay real. Create → confirm con un solo `DIRECT_PURCHASE_DEBIT` (`balance_after`) y `BALANCE_DEBITED`; rechazos `INSUFFICIENT_BALANCE`, `ACCOUNT_INACTIVE`, `HOLD_NOT_FOUND` (key = `holdId`), doble confirmación e `HOLD_EXPIRED` leído del broker antes de la confirmación tardía; reentrega por el broker con la misma respuesta y el mismo `eventId`, sin doble efecto; baja real por `STUDENT_UNENROLLED` en `courses.events` que libera el hold con `HOLD_RELEASED` sin `correlationId`. Subasta: crear, aumentar y ganar con un solo `AUCTION_WIN_DEBIT`; oferta perdida o cancelada sin tocar el ledger; oferta retirada que no se puede repetir, aumentar ni cobrar; aumentos rechazados; oferta sin TTL, por encima del tope o vencida antes del cierre; extensión del vencimiento de toda la orden |
| `HoldCommandParserTest` | unitario | formato de los comandos sueltos: campos obligatorios, UUID canónico, campos desconocidos ignorados, a qué responde cada rechazo (evento, orden o hold) y la extensión de vencimiento |
| `HoldCommandsDefaultFlagTest` | lee `application.properties` | los comandos prendidos por defecto, el TTL de compra directa y los topes de 16 y 63 días |
| `CoinHoldEntityTest` | unitario | la entidad: monto exacto, ids que entran en `CHAR(36)`, `increaseTo` que setea y no suma, extensión que nunca acorta, estados terminales que rechazan toda transición |
| `CoinHoldPersistenceTest` | JPA sobre H2 | ida y vuelta con valores exactos, `@Version` contra una copia vieja, `UNIQUE(account_id, order_id)` también después de liberar, varias cuentas en la misma meta, FK y `CHECK` del motivo, las consultas con y sin lock, y que el repositorio no expone borrados |
| `CommandReplyReadCommittedMySqlIntegrationTest` | MySQL 8 real | HU133: un create que esperó el lock ve el hold que otro confirmó mientras tanto y responde `HOLD_ALREADY_EXISTS`, en vez de chocar con la clave única como falla técnica |
| `HoldExpiryExtensionServiceImplTest` | unitario | la extensión (HU102): orden de locks, nunca acorta (rechaza la orden entera), acepta la misma fecha, deja afuera la compra directa y los holds resueltos o vencidos mientras se esperaba el lock, truncado a microsegundos y los topes por tipo |
| `HoldExpiryExtensionProcessorTest` | unitario | respuesta `HOLDS_EXPIRY_EXTENDED` con key `courseId:orderId`, lista vacía sin holds, rechazo `INVALID_TTL` después del rollback, reentrega sin extender de nuevo y falla técnica sin respuesta |
| `CollectiveChargeCommandParserTest` | unitario | formato del cobro en lote: los dos `settlement` sin valor por defecto, aportes repetidos (también en otra capitalización), lista vacía, ids que no son UUID, total ausente, 0 o negativo, ids más largos que la columna y campos extra de Mercado |
| `CollectiveChargeListenerTest` | unitario | un payload roto se responde `MALFORMED_COMMAND` y no va al DLT; un sobre sin `event_id` UUID, sin `producer` o con uno demasiado largo va al DLT |
| `CollectiveChargeProcessorTest` | unitario | todo o nada (aporte inexistente, de otra orden, de otro tipo, no `PENDING`, vencido, montos que no suman), `BATCH_TOO_LARGE` antes de leer un hold, orden de los locks por cuenta, reentrega, meta ya cobrada (HU134) y sus diferencias, carrera entre dos lotes, saldo negativo, key y auditoría sin ids de alumno |
| `CollectiveChargeServiceImplTest` | unitario | el `settlement` se lee del tipo de débito del ledger |
| `CollectiveChargeDefaultFlagTest` | lee `application.properties` | el cobro en lote prendido por defecto, el tope del lote y el handler detrás del flag |
| `CollectiveChargeMySqlIntegrationTest` | MySQL 8 real | meta cumplida y fallida con su tipo de débito, un aporte liberado o vencido que no deja cobrar a nadie, un saldo roto en la última cuenta que revierte a las demás, y la meta pedida otra vez con otro `event_id` (misma o distinta `settlement`) |
| `HoldCommandsMySqlIntegrationTest` (casino) | MySQL 8 real | Un `HOLD_CREATE_REQUESTED` con `CASINO_BUY_IN` se rechaza con `INVALID_ORDER_TYPE`, sin hold, sin reserva y sin asiento |
| `CoinsCollectiveDebitMySqlIntegrationTest` | MySQL 8 real | los dos débitos de la meta (`COLLECTIVE_PURCHASE_DEBIT` y `COLLECTIVE_FORFEIT_DEBIT`) entran en el `ENUM` de `coins_ledgers` y de su espejo de auditoría, el trigger copia el asiento y el evento se publica (H2 no lo prueba: su `CHECK` no es el `ENUM` de MySQL) |
| `CollectiveGoalKafkaIntegrationTest` | Kafka + MySQL 8 reales | meta colectiva de punta a punta: aportar, aumentar, extender y cobrar por el broker; reentrega sin cobrar de nuevo; meta ya cobrada con otro `event_id`; lote con total incorrecto que no cobra a nadie, y los tres motivos de devolución, después de los cuales el aporte ya no se cobra |
| `AiCreditsPurchaseMySqlIntegrationTest` | MySQL 8 real | compra de un paquete de Créditos de IA con los flags de prod (comandos por Kafka, holds por HTTP apagados): un solo `DIRECT_PURCHASE_DEBIT` y nada en el inventario; `GET /holds/{id}` y `GET /holds?course_id&student_id&order_id` le devuelven a un servicio con `accounting.account.read` todos los campos que exige el verificador de LLM (`COMMITTED` después de confirmar, `PENDING` antes); sin el scope es 403 y desde otra organización, 404 |
| `CoinHoldDeactivationAdapterTest` | unitario | liberación por baja: todos los `PENDING` a `RELEASED` con `ACCOUNT_DEACTIVATED`, un `HOLD_RELEASED` por hold, cuenta sin holds, `reservedBalance` descuadrado como error crítico; línea `HOLDS_RELEASED_BY_DEACTIVATION` (actor de Cursos o del sistema, una por baja, ninguna sin holds ni ante el `CRITICAL`) |
| `CoinHoldDeactivationMySqlIntegrationTest` | MySQL 8 real | la liberación por baja persiste con `app.holds.commands.enabled=false`, sin asientos en el ledger; rollback de quien llama no deja nada a medias |
| `CoinHoldExpirationTest` | unitario | `expireHold` (orden de locks, hold inexistente, resuelto o no vencido, `CRITICAL` sin recortar, payload de `HOLD_EXPIRED`, sin ledger) y el job (transacción por hold, fallos aislados, saturación con lote lleno y no con lote parcial (#166), lote vacío, lote ≤ 0, `REQUIRES_NEW` + READ COMMITTED, métricas de la corrida y de cada hold, corrida que falla al listar) |
| `CoinHoldMetricsTest` | unitario | nombres y tags de `accounting.holds.*`, series en 0 al arrancar, el comando aplicado se cuenta recién con el commit (y nunca si se revierte), motivo en minúsculas, reentrega sin motivo, holds del job por resultado |
| `CoinHoldExpirationConfigurationTest` | contexto mínimo | sin el flag no hay job; con el flag y los comandos apagados, el job existe |
| `CoinHoldExpirationMySqlIntegrationTest` | MySQL 8 real | con los comandos apagados: el hold vencido queda `RELEASED/TTL_EXPIRED`, baja `reservedBalance`, sale `HOLD_EXPIRED` y no hay asiento; el que no venció queda intacto |
| `CoinHoldConcurrencyMySqlIntegrationTest` | MySQL 8 real, concurrente | HU135: muchos comandos a la vez sobre una cuenta, un hold y una meta, sin aserciones de tiempo. Nunca se reserva más que el saldo, un hold termina en un solo estado con un solo asiento como mucho, la liberación y el job no liberan dos veces, la misma confirmación entregada varias veces debita una vez, varios lotes iguales de la misma meta cobran cada aporte una sola vez, y un lote es todo o nada frente a la liberación de uno de sus aportes, también cuando el lote gana (forzado con un lock de la prueba). Detalle en `docs/observability/metrics.md`, "Holds de monedas" |
| `CoinHoldSingleDefenseMySqlIntegrationTest` | MySQL 8 real | HU136: segunda defensa, por el listener, de las reglas que en la evidencia por mutación detectaba un solo test unitario: un aporte colectivo no se confirma suelto, Mercado no libera con `TTL_EXPIRED` ni `ACCOUNT_DEACTIVATED`, la extensión no acorta ni toca la compra directa de la misma orden, y una subasta no pasa sus 16 días aunque una meta pueda llegar a 63 |
| `CoinHoldBenchmark` | medición, fuera del `verify` | HU135: tiempos de cada comando, de muchos comandos a la vez, del cobro en lote de 10 a 200 aportes y del job de vencimiento, y los `EXPLAIN` de las consultas del camino de los holds. Se corre a mano; resultados en `docs/observability/metrics.md`, "Holds de monedas" |

El test de MySQL necesita Docker (Testcontainers).

`./mvnw verify` al 27/09/2026 (con las correcciones de la review de la PR #31): 710 tests, 0 fallos; 0 violaciones de Checkstyle; PMD limpio.
Los tipos que documentan el contrato llevan `@SuppressWarnings("PMD.CommentSize")`, igual que en
monedas; no se tocó `.code_quality/pmd_rules.xml`.

### Evidencia por mutación (HU136, 2026-10-21)

Pasar los tests no alcanza: hay que ver que **fallan cuando el código se rompe**. Con el mismo método que
inventario (`inventory-reference.md`, 6.5), se rompió el código de holds a propósito, de a una regla por vez,
y se corrieron las pruebas de holds. Ninguna mutación se commiteó.

| # | Qué se rompió | Dónde | Quién lo detecta |
|---|---|---|---|
| 1 | Crear un hold aunque la orden ya tenga uno, en cualquier estado | `HoldTransactionServiceImpl.createHold` | `anExistingHoldForTheOrderInAnyStatusIsRejected` (3 estados), `aReleasedOrderCannotGetASecondHold`, `aWithdrawnBidReturnsTheCoinsAndCannotBeMadeAgain` y `aCreateThatWaitedForTheLockSeesTheHoldCommittedMeanwhileAndIsRejected` |
| 2 | Controlar el saldo contra el total, sin restar lo reservado | `requireAvailable` | `amountAboveTheAvailableBalanceIsRejected`, `increaseWhoseDeltaIsNotCoveredIsRejected` y `manyCreatesOnOneAccountNeverReserveMoreThanTheBalance` |
| 3 | Que el aumento **sume** el monto nuevo en lugar de reemplazarlo | `increaseHold` | 4 tests, entre ellos `increaseHoldSetsTheNewTotalAndReservesOnlyTheDelta` y `increaseAndConfirmOfOneBidDebitTheAmountTheHoldHadWhenConfirmed` |
| 4 | Permitir aumentar una compra directa | `HoldOrderType.allowsIncrease` | `increaseOnADirectPurchaseIsRejected` y `increaseToRejectsADirectPurchase` |
| 5 | No controlar el vencimiento al confirmar | `charge` | `anExpiredHoldIsNotConfirmedEvenBeforeTheJobReleasesIt` y `aConfirmRacingTheJobOnAnExpiredHoldNeverDebits` |
| 6 | Permitir confirmar suelto un aporte de una meta colectiva | `confirmHold` | `aCollectiveGoalContributionIsNotConfirmedOnItsOwn` (unitario) y `aCollectiveContributionCannotBeConfirmedOnItsOwn` (MySQL) |
| 7 | Confirmar sin bajar `reservedBalance` | `charge` | 10 tests, entre ellos `confirmDebitsTotalAndReservedAndRecordsTheLedgerEntry`, `aReachedGoalChargesEveryContributor` y 4 de concurrencia |
| 8 | Debitar siempre `DIRECT_PURCHASE_DEBIT`, también en una subasta | `debitTypeOf` | `confirmDebitsTotalAndReservedAndRecordsTheLedgerEntry` y `auctionBidIsCreatedIncreasedAndConfirmedWithOneLedgerDebit` |
| 9 | Liberar bajando también `totalBalance` | `releaseHold` | 8 tests, entre ellos `releaseReturnsTheReserveWithoutTouchingTheTotal`, los 3 motivos colectivos y `confirmAndReleaseOfTheSameHoldEndInOneStateAndAtMostOneDebit` |
| 10 | Recortar `reservedBalance` a 0 en lugar de cortar con `CRITICAL` | `StudentAccountEntity.releaseReservedBalance` y `chargeReservedBalance` (#517) | 4 tests: confirm, release, job de vencimiento y baja de cuenta (`...IsACriticalErrorNotClamped`, `...StopsTheConfirmation`, `...StopsTheRelease`) |
| 11 | Aceptar `TTL_EXPIRED` como motivo de liberación desde Mercado | `HoldCommandParser` | `accountingOnlyReleaseReasonsAreRejected`, `releaseReasonsMarketMayNotSendAreRejected` y `marketCannotReleaseWithAReasonThatBelongsToAccounting` (MySQL) |
| 12 | Aceptar un id que no es UUID | `HoldCommandParser.isUuid` | 19 tests de los parsers, del listener y de MySQL, entre ellos `isUuidChecksTheCanonicalFormat` y `orderIdWithoutUuidFormatIsRejectedCleanlyInsteadOfFailingTheOutboxInsert` |
| 13 | Extender también un hold que venció mientras se esperaba el lock | `HoldExpiryExtensionServiceImpl` | `aHoldThatExpiresWhileWaitingForTheLockIsNotExtended` y `aHoldAlreadyDueIsNotExtended` |
| 14 | Permitir que la extensión acorte un vencimiento | ídem | `anExpirationBeforeACurrentOneRejectsTheWholeOrderWithoutChanges` (unitario). Ver la nota de abajo: contra MySQL es una mutación equivalente |
| 15 | Extender también las compras directas | ídem | `aDirectPurchaseHoldIsLeftOutWithoutLockingItsAccount` (unitario) y `anExtensionLeavesADirectPurchaseOfTheSameOrderOut` (MySQL). La de MySQL termina en error, no en una aserción: con la mutación, `HoldsProperties.maxTtlSecondsFor` lanza para `DIRECT_PURCHASE` antes de que el test llegue a mirar el hold. La mutación queda detectada igual |
| 16 | Aplicar el tope de 63 días también a una subasta | ídem | `anAuctionExpirationBeyondItsCapIsRejectedWithoutChanges` (unitario) y `anAuctionCannotBeExtendedBeyondItsOwnCap` (MySQL) |
| 17 | Que el job venza un hold que todavía no venció | `CoinHoldExpirationServiceImpl` | 5 tests, entre ellos `aHoldThatIsNotDueYetIsLeftAlone`, `aHoldExpiringExactlyNowIsNotDueYet` y `releaseAndTheExpirationJobReleaseADueHoldOnlyOnce` |
| 18 | Que el job libere sin bajar `reservedBalance` | ídem | 5 tests, entre ellos `anOverdueHoldIsReleasedAndHoldExpiredIsWrittenWithoutLedger` y `anExpiredHoldIsReleasedWithHoldExpiredAndTheOtherStaysPending` |
| 19 | No controlar que el lote sume lo que espera Mercado (antes y después de cobrar) | `CollectiveChargeProcessor` | `whenTheStoredAmountsDoNotAddUpToTheExpectedTotalNothingIsCharged`, `whenWhatWasChargedDoesNotMatchTheExpectedTotalTheBatchIsRejected` y `theBatchRejectionCarriesTheGoalAndItsCohort` |
| 20 | No ordenar el lote por cuenta antes de cobrar | ídem | `locksTheAccountsSortedByAccountAndNotAsMarketListedThem` |
| 21 | Que el reenvío de HU134 ignore el `settlement` | `ChargedGoalFinder` | `anotherSettlementThanTheFirstChargeIsAMismatch` y `aChargedGoalAskedAgainWithAnotherSettlementIsStillAMismatch` |
| 22 | Que el rechazo por carrera no busque si la meta ya se cobró | `CollectiveChargeProcessor.rejectionReply` | `aBatchThatFoundTheGoalChargedByAnotherOneAnswersTheConfirmation` y `severalBatchesOfOneGoalAtOnceChargeEachContributionOnce` |
| 23 | Que la baja de cuenta no ponga en 0 lo reservado | `CoinHoldDeactivationAdapter` | 10 tests del adaptador, de MySQL y de la consulta de holds de una cuenta inactiva |
| 24 | Contar la métrica antes del commit | `CoinHoldMetrics` | `anAppliedCommandWaitsForTheCommit`, `aRolledBackCommandIsNeverCounted`, `aRejectionWaitsForTheCommitOfItsOwnTransaction` y `aRolledBackRejectionIsNeverCounted` |

**Las 24 se detectan.** Detalles:
- La 20 se esperaba difícil, porque el riesgo real (dos lotes que se traban) depende de cómo se crucen los locks. La detecta un test unitario
  que controla en qué orden se bloquean las cuentas, sin necesitar un deadlock real.
- Las 6, 11, 14, 15 y 16 las detectaba **un solo** test o un solo par de tests unitarios. Para no depender de ellos se sumó
  `CoinHoldSingleDefenseMySqlIntegrationTest`: las mismas reglas contra MySQL y por el listener, mirando la respuesta a Mercado y que no se
  movieron el hold, los saldos, el ledger ni el vencimiento. Se volvieron a correr las cinco mutaciones contra esa clase sola: detecta la 6,
  la 11, la 15 y la 16.
- **La 14 no la puede detectar una prueba contra MySQL, y no es una falta de prueba.** La regla tiene dos defensas en el código: el servicio
  compara todos los holds antes de cambiar alguno, y `CoinHoldEntity.extendExpiration` rechaza por su cuenta un acortamiento. Sin la del
  servicio, la de la entidad lanza el mismo `INVALID_TTL` y la transacción vuelve atrás entera, así que desde afuera el resultado es igual:
  es una mutación equivalente. La del servicio solo la ve el test unitario, que no tiene rollback. Sacando **las dos** defensas a la vez, la
  prueba de MySQL falla (`anExtensionThatWouldShortenAHoldRejectsTheWholeOrder`).

**Cómo se corrió.** Para cada mutación: cambiar la línea, correr
`./mvnw test -Djacoco.skip=true "-Dtest=ar/edu/utn/frc/tup/p4/coinholds/**/*Test,!**/*Kafka*,CoinHoldMetricsTest,CoinsCollectiveDebitMySqlIntegrationTest"`
(33 clases, 372 tests, unos 2 minutos con Docker; las 24 mutaciones de la tabla se midieron antes de sumar `CoinHoldSingleDefenseMySqlIntegrationTest`, con 32 clases y 366 tests) y deshacer el cambio con `git checkout`. Sin mutaciones, ese mismo conjunto pasa entero.
Las pruebas de Kafka (`HoldCommandsKafkaIntegrationTest`, `CollectiveGoalKafkaIntegrationTest`) quedaron afuera por tiempo: no se midió si
detectan algo que las demás no.

## 8. Holds activos de un alumno (N0.3)

Dos consultas HTTP de los holds `PENDING` de un alumno en un curso, para el front.
Las atiende `CoinHoldAccountController` con el mismo servicio de consulta que
`GET /holds/{holdId}` (`CoinHoldQueryServiceImpl`) y con el mismo flag,
`app.holds.queries.enabled`, que no depende de `app.holds.commands.enabled`.

| Endpoint | Rol | Alumno |
|---|---|---|
| `GET ${app.api.private-path}/courses/{courseId}/accounts/me/coin-holds` | `STUDENT` | sale de `X-User-Id`; cualquier `studentId` que mande el cliente se ignora |
| `GET ${app.api.private-path}/courses/{courseId}/accounts/{studentId}/coin-holds` | `ADMIN` | el del path; deja una línea `COIN_HOLDS_QUERY` en `accounting.audit` |

Respuesta (snake_case, `SnakeCaseContractTest`): `{ "active_holds": [ { hold_id, order_id, order_type, amount, expires_at } ] }`, con el
vencimiento más próximo primero (`CoinHoldRepository.findPendingByAccount`, lectura sin lock).

- Una cuenta inexistente es un error, nunca la lista vacía, igual que el historial de monedas
  (decisión 2026-10-28): `/me` responde `404` `ACCOUNTING_ACCOUNT_PROVISIONING` (como
  `GET /accounts/me`) y `/{studentId}`, `404` `ACCOUNTING_ACCOUNT_NOT_FOUND`. La lista vacía
  queda para una cuenta sin holds `PENDING`. Una cuenta inactiva da la lista vacía: la baja ya
  liberó sus holds.
- **No validan la matrícula contra Cursos**, a diferencia de `GET /accounts/me`, que pide
  `PARTICIPANT_READ`. Siguen el mismo criterio que `CoinsHistoryServiceImpl`: `/me` solo lee
  la cuenta del que llama. Si más adelante se exige, es un seguimiento con persona 1.
- La línea de auditoría sigue el formato del historial de monedas. Cuando la cuenta no existe
  también queda, como `REJECTED` con `reason=ACCOUNT_NOT_FOUND` (con `recordNow`, porque la
  excepción revierte la transacción de lectura).

| Test | Tipo | Cubre |
|---|---|---|
| `CoinHoldQueryServiceImplTest` | unitario | el alumno sale de la identidad, orden del repositorio, cuenta inexistente como `AccountNotYetProvisionedException` (`/me`) o `AccountNotFoundException` (ADMIN), línea de auditoría del ADMIN (también sin cuenta, `REJECTED`) |
| `CoinHoldAccountControllerSecurityTest` | cadena de seguridad real | 200 por rol, 403 para cualquier otro rol o un servicio, 401 anónimo, `/me` ignora un `studentId` del cliente, la respuesta no trae ids de cuenta ni de alumno |
| `CoinHoldAccountQueryMySqlIntegrationTest` | MySQL 8 real | solo vuelven los `PENDING`, solo del alumno y del curso pedidos, en orden de vencimiento; `/me` con un `studentId` ajeno devuelve los del que llama; una cuenta inactiva, con sus holds liberados por el puerto de la baja (`AccountCoinReservationsPort`), devuelve la lista vacía; sin cuenta, `404` con `ACCOUNTING_ACCOUNT_PROVISIONING` en `/me` y `ACCOUNTING_ACCOUNT_NOT_FOUND` en la de ADMIN |
| `CoinHoldQueryFlagOffTest` | contexto | con el flag apagado tampoco existe este controller |

## 9. Métricas

Las publica `CoinHoldMetrics` en `/actuator/prometheus` y se ven en la fila "Holds de monedas"
del dashboard de Grafana (`docs/observability/grafana/accounting-dashboard.json`). Siguen la
convención de `docs/observability/metrics.md`: ningún id en los tags.

| Métrica (Prometheus) | Tags | Qué cuenta |
|---|---|---|
| `accounting_holds_commands_total` | `command`, `transport`, `result`, `reason` | cada comando de Mercado: `applied` (la transición se aplicó), `rejected` (`HOLD_REJECTED`, con su motivo), `duplicate` (reentrega: se reenvió la respuesta guardada) o `conflict` (solo por HTTP: un `request_id` reusado con otro cuerpo, 409) |
| `accounting_holds_expiration_runs_total` | `result` | corridas del job de vencimiento: `completed` o `failed` (no pudo listar los holds) |
| `accounting_holds_expiration_holds_total` | `result` | holds que listó el job: `expired`, `skipped` (un confirm o release ganó el lock) o `failed` (queda `PENDING` para la corrida siguiente) |

- **Valores de los tags.** `command`: `create`, `increase`, `confirm`, `release`, `expiry_extend`. `reason`: el
  `HoldRejectionReason` en minúsculas (`insufficient_balance`, `invalid_hold_state`, ...) o
  `none` si no hubo rechazo.
- **Cuándo se cuenta.** Un comando aplicado y un rechazo se cuentan con el commit de su
  transacción, igual que la línea de auditoría: si se revierte, no se cuenta. Una reentrega se
  cuenta en el momento, porque corre después de las dos transacciones. El job cuenta cuando
  termina la corrida, con cada hold ya confirmado en su propia transacción.
- **Series en 0.** Todas las combinaciones conocidas se registran en 0 al arrancar, así
  `increase()` ve el primer comando de cada pod.
- **Qué mirar.** Un `rejected` con `insufficient_balance` en un `confirm` acompañado de un
  `CRITICAL` en el log es un invariante roto, no un rechazo común. Si no hay corridas
  `completed` en la última hora, el job de vencimiento está parado (corre cada 45 s).

Consultas de los paneles:

```promql
sum by (command, result) (increase(accounting_holds_commands_total{job="$job"}[1h]))
sum by (reason) (increase(accounting_holds_commands_total{job="$job", result="rejected"}[1h]))
sum by (result) (increase(accounting_holds_expiration_runs_total{job="$job"}[1h]))
sum by (result) (increase(accounting_holds_expiration_holds_total{job="$job"}[1h]))
```

## 10. `HOLD_REJECTED` y `HOLD_RELEASED`

Se confunden porque los dos pueden ser la respuesta a un `HOLD_RELEASE_REQUESTED`, pero no son
dos caminos paralelos: son los dos resultados posibles de un comando.

| | `HOLD_REJECTED` | `HOLD_RELEASED` |
|---|---|---|
| Qué dice | el comando **no** se pudo aplicar | el hold se liberó |
| A qué responde | a cualquiera de los cinco comandos | a un `HOLD_RELEASE_REQUESTED`, y también sale sin comando en la baja de cuenta |
| Estado del hold | no cambia (o no existe) | pasa de `PENDING` a `RELEASED` |
| Saldos | no se tocan: la transacción del intento se revirtió entera | `reservedBalance` baja en el monto del hold y vuelve al disponible |
| Campo de motivo | `reason`: por qué falló, común a los cinco comandos (`HOLD_NOT_FOUND`, `INVALID_HOLD_STATE`, `INSUFFICIENT_BALANCE`, `MALFORMED_COMMAND`, ...) | `releaseReason`: por qué se devuelven las monedas (los siete que manda Mercado: `AUCTION_LOST`, `AUCTION_CANCELLED`, `AUCTION_BID_WITHDRAWN`, `PURCHASE_NOT_COMPLETED`, `COLLECTIVE_GOAL_NOT_REACHED`, `COLLECTIVE_CANCELLED` y `COLLECTIVE_LATE_CONTRIBUTION`; `ACCOUNT_DEACTIVATED` en la baja) |
| `correlationId` | el `eventId` del comando | el `eventId` del comando; **nulo** en la baja, porque no responde a ningún comando |
| Ledger | nada | nada: liberar nunca debita |

El vencimiento por TTL no usa ninguno de los dos: publica `HOLD_EXPIRED` (sección 6, "Vencimiento
por TTL"). Para Mercado el efecto es el mismo que un `HOLD_RELEASED` con `TTL_EXPIRED`: el hold
quedó `RELEASED` y una confirmación posterior recibe `HOLD_REJECTED` con `INVALID_HOLD_STATE`.

## 11. Matriz de permisos

**HTTP** (todo bajo `${app.api.private-path}`, solo por el Gateway; los cuatro endpoints se prenden
con `app.holds.queries.enabled`):

| Endpoint | Quién | Permiso (`@RequirePermission`) | Regla de negocio | Si no |
|---|---|---|---|---|
| `GET /holds/{holdId}` | `MS` + `accounting.account.read` (Mercado; LLM, #434) | `accounting.account.read` como scope de servicio | devuelve el hold en cualquier estado | 403 a cualquier persona y a un `MS` sin el scope; 404 si no existe o es de otra organización; organización según P9 (sección 12) |
| `GET /holds?course_id=&student_id=&order_id=` | `MS` + `accounting.account.read` (Mercado; LLM, #434) | ídem | el hold de esa orden para ese alumno y cohorte, en cualquier estado | 403 a cualquier persona y a un `MS` sin el scope; 404 si no existe la cuenta o el hold; 400 si falta un parámetro |
| `GET /courses/{courseId}/accounts/me/coin-holds` | `STUDENT` | `accounting.coins-self.read` (`COINS_SELF_READ`), rol legacy `STUDENT` | el alumno sale de `X-User-Id`; un `studentId` que mande el cliente se ignora | 403 a otro rol o a un servicio; 404 sin `X-Organization-Id` |
| `GET /courses/{courseId}/accounts/{studentId}/coin-holds` | `ADMIN` | `accounting.coins.read` (`COINS_READ`), rol legacy `ADMIN` | el servicio exige además ADMIN; deja una línea `COIN_HOLDS_QUERY` en la auditoría | 403 a otro rol o a un servicio; 404 sin `X-Organization-Id` |

Las dos rutas de persona llevan `@PreAuthorize(AccountingPermissions.PERSON)` más su
`@RequirePermission`. Con `authz.mode=off` (el default) decide el rol legacy, como antes; el
código de permiso solo decide con `authz.mode=on` (`CLAUDE.md`, "Multi-organización y permisos").

Sin identidad, los cuatro responden 401. Lo verifican `CoinHoldQueryControllerSecurityTest` (para
los dos `GET /holds`), `CoinHoldAccountControllerSecurityTest` (para los otros dos) y la fila de
cada endpoint en `EndpointPermissionMatrixTest`. El scope de `GET /holds/{holdId}` entró con la #205
(`ServiceScopes.SERVICE_WITH_ACCOUNT_READ`).

**Kafka** (`accounting.events`, con `app.holds.commands.enabled=true`):

| Mensaje | Quién lo manda | Quién lo recibe |
|---|---|---|
| `HOLD_CREATE_REQUESTED`, `HOLD_INCREASE_REQUESTED`, `HOLD_CONFIRM_REQUESTED`, `HOLD_RELEASE_REQUESTED`, `HOLD_EXPIRY_EXTEND_REQUESTED` | Mercado | Accounting |
| `HOLD_CREATED`, `HOLD_INCREASED`, `HOLD_CONFIRMED`, `HOLD_RELEASED`, `HOLDS_EXPIRY_EXTENDED`, `HOLD_REJECTED` | Accounting, como respuesta | Mercado |
| `COLLECTIVE_PURCHASE_CONFIRM_REQUESTED` (cobro en lote, con `app.holds.collective.enabled=true`) | Mercado | Accounting |
| `COLLECTIVE_PURCHASE_CONFIRMED`, `COLLECTIVE_PURCHASE_REJECTED` | Accounting, como respuesta | Mercado |
| `HOLD_RELEASED` sin `correlationId` (baja de cuenta) y `HOLD_EXPIRED` | Accounting, sin comando previo | Mercado |

Kafka no lleva identidad: Accounting no autoriza un comando por su `producer`, solo lo guarda en
`processed_events` y en la auditoría. La protección es que el bus solo es accesible dentro de la
red privada de la plataforma. Un `HOLD_RELEASE_REQUESTED` con un motivo que solo puede poner
Accounting (`TTL_EXPIRED`, `ACCOUNT_DEACTIVATED`) se rechaza con `MALFORMED_COMMAND`.

## 12. Organización (multi-organización, desde el 2026-10-28)

Entró con #352 (base de Identidad) y #405 (sin valores por defecto de TUP). El detalle general
está en `CLAUDE.md`, "Multi-organización y permisos", y en `docs/identity-adoption-plan.md`; acá
solo lo que toca a los holds. Leído del código de `develop` (`e1ba63e1`, 2026-11-07), con P9
(2026-10-30: el header es la única fuente de la organización de un servicio) ya aplicado.

**De dónde sale la organización.** `coin_holds` no tiene columna propia: el hold es de la
organización de su cuenta (`student_accounts.organization_id`, `NOT NULL`, sin `DEFAULT`).
`OrganizationContext` es la organización del trabajo en curso, y la abre:

| Camino | Quién la abre | Sin organización |
|---|---|---|
| Comandos de Mercado y cobro en lote | `InboundEventDispatcher.organizationOf`: header `organization_id` o 7.º campo del sobre | DLT sin reintentos, antes de la idempotencia (sección 4) |
| Baja de cuenta (`CoinHoldDeactivationAdapter`) | el listener de `courses.events`, con la organización del evento de Cursos | ídem |
| Vencimiento por TTL | `CoinHoldExpirationServiceImpl.expireHold`, con la de la cuenta de cada hold (el job lista holds de todas) | no aplica: la cuenta siempre tiene una |
| Lectura de los TTL `t08.holds.*` | `HoldParametersBootstrap`, una organización por vez (las que tienen cuentas), cada 5 minutos | sin organización no se lee nada: rige el valor de fábrica |
| Rutas de servicio (`GET /holds/{holdId}` y `GET /holds?course_id=&student_id=&order_id=`) | `GatewayIdentityFilter`, desde el header `X-Organization-Id`, que el Gateway escribe con el `org_id` del token de servicio. El `?organization_id=` de la query solo se compara (P9) | sin el header, 403 `organization-required` (`OrganizationContextInterceptor`). Con la query: ausente pasa, distinta del header es 403 `organization-mismatch` y una que no es UUID, 400 |
| Rutas de persona (`/me/coin-holds`, `/{studentId}/coin-holds`) | `GatewayIdentityFilter`, desde `X-Organization-Id` | 404 idéntico al de una ruta inexistente (`OrganizationContextInterceptor`), antes del control de rol |

**Dentro de una organización, una cuenta de otra se lee como inexistente.**
`JpaStudentAccountRepository` agrega el filtro a `findByKey`/`lockByKey` y descarta en
`findById`/`lockById` la cuenta de otra organización. Para los holds eso significa:

- `GET /holds/{holdId}` de una cuenta de otra organización responde el mismo 404 que un hold que
  no existe: `CoinHoldQueryServiceImpl.getHold` busca la cuenta del hold por alumno y cohorte, y esa
  búsqueda solo ve la organización en curso (test `aHoldOfAnAccountOfAnotherOrganizationIsNotFound`).
  `GET /holds?course_id=&student_id=&order_id=` (`getHoldByOrder`) igual: sin la cuenta, 404.
- Un create de un alumno y cohorte de otra organización no encuentra la cuenta: `HOLD_REJECTED`
  con `ACCOUNT_NOT_FOUND`.
- Un increase, confirm o release de un hold de otra organización: `holds.findById` lo encuentra
  (`coin_holds` no filtra), pero `accounts.lockById` no ve su cuenta y lanza
  `AccountNotFoundException`, así que la respuesta es `ACCOUNT_NOT_FOUND`, **no**
  `HOLD_NOT_FOUND`. Leído del código, sin test propio (sección 6).
- La extensión y el cobro en lote buscan los holds de una orden sin filtrar por organización
  (`findPendingByCourseOrder`); el filtro lo pone el bloqueo de cada cuenta. Como un `courseId` es
  de una sola organización, en la práctica no se mezclan. Si igual aparece un aporte de una cuenta
  de otra organización, el cobro en lote se rechaza entero con `ACCOUNT_NOT_FOUND` y no cobra a
  nadie (test `aContributionOfAnotherOrganizationRejectsTheBatchInsteadOfFailing`).

**Respuestas.** Todo lo que publican los holds (`HOLD_*`, `HOLDS_EXPIRY_EXTENDED`,
`COLLECTIVE_PURCHASE_*`, `HOLD_EXPIRED`) sale con la organización del trabajo: `OutboxEventWriter`
la toma con `OrganizationContext.require()` y el relay la publica como header `organization_id` y
como 7.º campo del sobre. **Escribir en el outbox fuera de un `OrganizationContext` lanza**: un
flujo nuevo de holds que publique algo (un job, un comando) tiene que abrir el contexto antes, como
`expireHold`. La idempotencia de los comandos es por `(organization_id, event_id)`.

**Para no romperlo en los tests.**

- Un mensaje por el broker se arma con `TestOrganizations.kafkaRecord(topic, key, value)`, que
  pone el header; uno que llama al despacho directo pasa la organización como argumento (#409).
- Un pedido HTTP de persona o de servicio lleva `X-Organization-Id`. Uno de servicio puede llevar
  además `?organization_id=`, y tiene que coincidir con el header.
- Un insert a mano en `student_accounts` completa `organization_id`.
- La base local que ya aplicó `V20261024030000` o `V20261024030100` antes de #405 no arranca (se
  editaron en el lugar y cambió su checksum): se recrea con `docker compose down -v` en `.compose/`.
