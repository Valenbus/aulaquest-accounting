# Contrato: holds de monedas para las subastas (Sprint 3)

> **Estado (2026-10-20): contrato de Accounting, comunicado a Mercado.** Reemplaza a la propuesta del
> 2026-10-10. Cada punto dice si está **acordado** (Mercado lo confirmó o ya lo usa), **comunicado**
> (Accounting lo decidió y se lo avisó a Mercado, sin respuesta escrita todavía) o **decidido**
> (decisión de Accounting registrada en tpi-accounting#278, donde Mercado puede pedir un cambio). "Hoy" está verificado contra `develop` al
> 2026-10-17.

## Contexto

Las subastas entran en el Sprint 3. Del lado de Accounting, los comandos de holds ya aceptan
`orderType = AUCTION_BID` y el ciclo completo está probado contra un broker real
(`HoldCommandsKafkaIntegrationTest`, #244): create, increase que fija el total, confirm con un único
`AUCTION_WIN_DEBIT`, release con `AUCTION_LOST` y `AUCTION_CANCELLED`, y vencimiento antes del
cierre.

Cómo funciona una subasta:

1. Cada postor tiene **un único hold `AUCTION_BID` por subasta**, con `order_id` = el id de la
   subasta.
2. Si mejora su oferta, Mercado manda `HOLD_INCREASE_REQUESTED` con el total nuevo.
3. Al cerrar, el hold del ganador se confirma (`AUCTION_WIN_DEBIT`) y los demás se liberan con
   `AUCTION_LOST`.
4. Si la subasta se cancela, se liberan todos con `AUCTION_CANCELLED`.

## 1. TTL de un hold de subasta — decidido (#278)

**Hoy:** `AUCTION_BID` acepta un `ttl_seconds` positivo de hasta el tope de la organización (de
fábrica, 16 días); un valor ausente, cero,
negativo, mayor al tope o que desborde la fecha se rechaza con `INVALID_TTL`. En `DIRECT_PURCHASE` el TTL lo fija Accounting
(`t08.holds.direct_purchase_ttl_seconds`, 300 s de fábrica) y el que manda Mercado se ignora.

**Contrato:** se aceptan los 15 días que pidió Mercado, con un tope configurable de **16 días de
fábrica** (`t08.holds.auction_max_ttl_seconds`, el catálogo admite hasta 30 días): un `ttl_seconds`
mayor se rechaza con `INVALID_TTL`. Vale también para la extensión de vencimiento del punto 3 (no más
que el tope desde el pedido). La meta colectiva (`COLLECTIVE_PURCHASE`) tiene su propio tope, de
**63 días de fábrica** (`t08.holds.collective_max_ttl_seconds`, hasta 90 días), porque una meta dura
hasta dos meses (decisión de Mercado en tpi-accounting#310). Backoffice fija los dos por organización,
así que el tope vigente depende de la organización. Decisión de Accounting
registrada en tpi-accounting#278; implementado en HU99 T04 y T05 (tpi-accounting#282, mergeada). Con el cálculo de
Mercado (cierre de hasta 14 días + 24 h) no les cambia nada.

## 2. Mejorar una oferta — acordado

**Hoy y contrato:** `HOLD_INCREASE_REQUESTED` **setea** el total nuevo, que tiene que ser
estrictamente mayor que el actual (si no, `INVALID_AMOUNT`, RF-INT-05); reserva solo la diferencia
(sin disponible, `INSUFFICIENT_BALANCE`) y **conserva el vencimiento original**. Un increase repetido
con el mismo `event_id` responde lo mismo sin volver a aplicarse (`CommandReplyProcessor`).
Mercado confirmó el payload de `HOLD_INCREASED` en tpi-market#200 (2026-10-18): `amount` es el
total nuevo, no la diferencia, y si se rechaza un aumento mantiene la oferta anterior.

## 3. Hold del ganador que vence antes de liquidar — decidido (#278)

En la primera respuesta se le dijo a Mercado que no habría comando de renovación; la corrección del
2026-10-16 lo cambió.

**Contrato:** `HOLD_EXPIRY_EXTEND_REQUESTED` con `order_id`, `course_id` y `new_expires_at`
extiende los holds `PENDING` sin vencer de la orden y responde `HOLDS_EXPIRY_EXTENDED` con
`extended_hold_ids` y **key `course_id:order_id`** (hasta la 2.3.0 del AsyncAPI era el `order_id` solo; se alineó con la meta colectiva en tpi-notifications#222). Nunca acorta: una fecha pasada o anterior al vencimiento
de algún hold se rechaza entera con `INVALID_TTL`. Sirve si se extiende el cierre de una subasta
(y para la meta colectiva). Implementado en tpi-accounting#261 (mergeada). Solo alcanza a holds
`AUCTION_BID` y `COLLECTIVE_PURCHASE`: los de compra directa quedan afuera, porque su TTL lo fija
Accounting (decidido en #278; aplicado en tpi-accounting#282, mergeada).

**Confirm de un hold vencido (HU103):** un `HOLD_CONFIRM_REQUESTED` sobre un hold cuyo
`expires_at` ya pasó responde `HOLD_REJECTED` con `INVALID_HOLD_STATE`, aunque el job de vencimiento
todavía no lo haya liberado. Con el margen de Mercado (`holdExpiresAt − 90 s`) no debería pasarles;
queda registrado en tpi-accounting#278. Implementado en tpi-accounting#279 (mergeada).

## 4. Retiro de una oferta — acordado: sin reingreso

**Contrato:** el PRD (RF-INT-05) dice que el postor "puede aumentar su oferta pero nunca retirarla
ni bajarla". Mercado lo cambió con Hernán: es su decisión **DEC-032**, vigente desde el 2026-10-17, con
constancia escrita en tpi-market#200 (2026-10-20). El postor **puede retirar su oferta**, las monedas
vuelven al disponible sin cobro, y **después no puede volver a ofertar en esa subasta**. Mientras
participa, mejora la oferta sobre el mismo hold (punto 2). Mercado retiró el pedido de re-oferta y se
encarga de alinear el texto del PRD.

- El retiro es `HOLD_RELEASE_REQUESTED` con `release_reason: AUCTION_BID_WITHDRAWN`; responde
  `HOLD_RELEASED`. Sin asiento en el ledger.
- Un hold por postor y por subasta: `UNIQUE(account_id, order_id)` no cambia y `RELEASED` sigue siendo
  terminal. Según DEC-032, Mercado va a bloquear el reingreso antes de mandar otro create; si igual
  llega, Accounting responde `HOLD_ALREADY_EXISTS`.

**Estado:** Accounting ya acepta el motivo (tpi-accounting#323). **Mercado todavía no implementó el
retiro**: según su constancia, le falta persistir la exclusión del postor, la idempotencia, la
concurrencia y las respuestas tardías.

Los motivos que Mercado puede mandar en `HOLD_RELEASE_REQUESTED` son `AUCTION_LOST`,
`AUCTION_CANCELLED`, `AUCTION_BID_WITHDRAWN` y `PURCHASE_NOT_COMPLETED`, más los tres de la meta
colectiva. `TTL_EXPIRED` y `ACCOUNT_DEACTIVATED` los pone solo Accounting; si llegan de Mercado se
rechazan con `MALFORMED_COMMAND`.

## 5. `ITEM_CONFIRMED` reintentado para el ganador — resuelto

**Hoy:** un reintento de la misma orden no acredita el ítem dos veces, ni con el mismo `event_id`
ni con uno nuevo (índice único por cuenta y orden, issue #210, ficha 3 de
`docs/known-purchase-failures.md`). Es del dominio de inventario.

## 6. Cancelación de una subasta: liberar por postor — acordado

Mercado manda un `HOLD_RELEASE_REQUESTED` por postor, por `holdId`. Funciona hoy. No se implementa
`releaseHoldsByOrder`. `CoinHoldRepository.findPendingIdsByOrder` queda en el código.

## 7. Baja de un alumno durante una subasta abierta — acordado

**Contrato:** la baja de la cuenta (`STUDENT_UNENROLLED`) libera todos sus holds `PENDING` con
`ACCOUNT_DEACTIVATED` y publica un `HOLD_RELEASED` por hold, con `correlation_id` nulo. Mercado no
manda release: espera ese `HOLD_RELEASED` (ya lo resuelve por `holdId`, tpi-market#116) y lo trata
como "el postor quedó fuera". Si era el que iba ganando, Mercado decide quién gana. Un release que
Mercado mande igual recibe `INVALID_HOLD_STATE`. Mercado lo confirmó en tpi-market#200 (2026-10-18):
no manda un segundo release y no necesita `AUCTION_BIDDER_UNENROLLED`.

## 8. Lo que falta

- Usar `studentId:courseId` como key de Kafka en todos los comandos (se le pidió a Mercado).
- Del lado de Mercado: implementar el retiro (punto 4) y definir cómo liquida una subasta cuyo hold
  ya venció o se liberó (punto 3: la extensión se pide antes del vencimiento y no lo recupera).

Resuelto desde la versión anterior: el tope de TTL del punto 1 (#282) y la confirmación de Mercado de
los diez motivos de rechazo y del payload de `HOLD_INCREASED` (tpi-market#200, 2026-10-18).

## Resumen

| # | Tema | Estado | Contrato |
|---|---|---|---|
| 1 | TTL de hasta 15 días | Decidido (#278) | Se acepta; tope configurable por organización, 16 días de fábrica (#282, mergeada). La meta colectiva tiene el suyo, 63 días de fábrica (#310) |
| 2 | Increase | Acordado (tpi-market#200) | Setea el total, reserva el delta y conserva el vencimiento |
| 3 | Hold del ganador que vence | Decidido (#278) | `HOLD_EXPIRY_EXTEND_REQUESTED` (#261, mergeada; solo subasta y meta, #282 mergeada); confirm de un hold vencido rechazado (HU103, #279 mergeada) |
| 4 | Retiro de una oferta | Acordado (DEC-032 de Mercado, tpi-market#200) | `AUCTION_BID_WITHDRAWN`, sin reingreso; un hold por postor y subasta. Aceptado por Accounting; Mercado todavía no lo implementó |
| 5 | `ITEM_CONFIRMED` repetido | Resuelto | Acredita una sola vez (#210) |
| 6 | Cancelación | Acordado | Por postor; sin `releaseHoldsByOrder` |
| 7 | Baja durante la subasta | Acordado (tpi-market#200) | Libera con `ACCOUNT_DEACTIVATED`; Mercado lo trata como postor fuera |
