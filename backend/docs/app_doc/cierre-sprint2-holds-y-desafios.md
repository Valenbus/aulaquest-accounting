# Cierre del Sprint 2: holds de monedas y flujo de desafío

Estado al corte del release del Sprint 2 (2026-10-10), sobre `develop`. Cubre lo que quedó
abierto en dos dominios: holds de monedas (Nacho) y desafíos y monedas (Flor, cubierta por
Nacho en este cierre). Cada punto tiene uno de tres estados:

- **Implementado:** está en el código, con tests.
- **Riesgo aceptado:** no se arregla en este sprint, por decisión, y se dice por qué.
- **Sprint 3:** queda para el sprint siguiente, con dueño.

Nada de lo que figura como "propuesto" está acordado con el otro equipo.
La fila H2 incluye su resolución posterior en el Sprint 3.

---

## 1. Holds de monedas (compra directa con Mercado)

La parte de la compra que es de Accounting funciona y está probada contra un broker real
(`HoldCommandsKafkaIntegrationTest`): las monedas se reservan, se confirman y se debitan una sola
vez. Lo que hoy corta la compra es de Mercado: no publica `ITEM_CONFIRMED`
(tpi-market#132). Cuando lo arreglen, el flujo cierra sin tocar nada de holds. Cada caso de
falla de la compra, con su test y su responsable, está en el
[catálogo de fallas de la compra](../known-purchase-failures.md).

| # | Punto | Estado | Detalle |
|---|---|---|---|
| H1 | Auditoría de la liberación por baja | **Implementado** | `HOLDS_RELEASED_BY_DEACTIVATION`, con `AuditLogger.record` (sale con el commit de la baja). Ver [la doc de holds](coin-holds-reference.md) y `docs/observability/audit.md`. |
| H10 | Métricas de holds | **Implementado** | `accounting.holds.commands` (comandos de Mercado por comando, resultado y motivo) y las del job de vencimiento (corridas y holds por resultado), con su fila en Grafana. La del job (HU28 T10) estaba diferida al Sprint 3 y se adelantó. Ver [la doc de holds](coin-holds-reference.md), sección 9. |
| H2 | Carrera entre un `createHold` y la baja de la misma cuenta | **Resuelto en Sprint 3** | `AccountLifecycleServiceImpl.unenroll` y `AccountArchiveUnitImpl.archive` usan `READ_COMMITTED`. Dos tests MySQL fuerzan que `createHold` confirme después de la primera lectura de la baja y verifican que el hold se libera sin `CRITICAL` falso. Commit `c691ef6b` (PR #251). En el Sprint 3 el equipo aceptó convertir este aislamiento en regla general para todo flujo que bloquea y después lee (ver `CLAUDE.md`). |
| H3 | El flag `app.holds.commands.enabled` prende los cuatro comandos | **Riesgo aceptado** | Solo la compra directa está probada de punta a punta y es la única que usa Mercado. Si Mercado manda por error un `HOLD_INCREASE_REQUESTED` o un create con `AUCTION_BID`, se procesa sin prueba E2E (sí tiene tests unitarios y de MySQL). Las subastas son Sprint 3, cuando Mercado las implemente. |
| H4 | Liberar todos los holds de una orden (`releaseHoldsByOrder`, N0.5) | **Sprint 3, probablemente innecesario** (no se implementa: ver la actualización de abajo) | El caso de uso no existe: solo está la consulta del repositorio `CoinHoldRepository.findPendingIdsByOrder`, sin uso en producción. Mercado avisó (chat con Accounting, 2026-10-10) que al cancelar una subasta manda un `HOLD_RELEASE_REQUESTED` por postor, por `holdId`, que ya funciona. Se decide con las subastas si se implementa. |
| H5 | TTL de 300 s de la compra directa | **Riesgo aceptado** | `app.holds.direct-purchase-ttl-seconds=300` lo fija Accounting e ignora el `ttlSeconds` que manda Mercado. Mercado ya lo conoce: su propuesta de saga (orden C) usa un plazo interno de 120 s, por debajo. Como el job corre cada 45 s, un hold vencido se podía confirmar durante esa ventana; desde HU103 (#279) el confirm de un hold vencido se rechaza con `INVALID_HOLD_STATE`. |
| H9 | Preguntas de Mercado sobre subastas (chat con Accounting, 2026-10-10) | **Sprint 3** | TTL de hasta 15 días (hoy no hay máximo para `AUCTION_BID`), `HOLD_INCREASE_REQUESTED` que conserva el vencimiento original, un motivo propio para el retiro de una oferta y un `ITEM_CONFIRMED` repetido. Este último es de inventario: hoy solo se deduplica por `eventId`, así que un reintento con otro `eventId` y el mismo `orderId` acredita dos veces. Se responden con las subastas; el último, con Juli. |
| H6 | `GET /holds/{holdId}` exige el scope de servicio | **Implementado** | Exige `ServiceScopes.SERVICE_WITH_ACCOUNT_READ` (`MS` + `accounting.account.read`) desde la #205; Mercado ya configuró el scope (tpi-market#139). |
| H7 | Motivos de rechazo de holds sin confirmar con Mercado | **Propuesto** (confirmado el 2026-10-18 en tpi-market#200, ver la actualización de abajo) | `ACCOUNT_INACTIVE`, `INVALID_ORDER_TYPE`, `INVALID_TTL`, `MALFORMED_COMMAND`, el payload de `HOLD_INCREASED` y el tope de `ttlSeconds`. Se confirman en el Sprint 3, junto con las respuestas de H9. |
| H8 | `@Version` en `coin_holds` y un solo cálculo de `reservedBalance` | **Cálculo único: resuelto (#240). `@Version`: Sprint 3** (hecho en `V20261017002106`) | El cálculo vivía en `CoinHoldReserves.reservedWithout`, que usaban las tres clases, con la misma regla (nunca se recorta). Desde la #517 lo hace la cuenta (`StudentAccount.releaseReservedBalance` y `chargeReservedBalance`) y `reservedWithout` ya no existe. `@Version` sigue pendiente, con el diseño acordado en la revisión del #31 (ya hecho: ver la actualización de abajo). |

## 2. Flujo de desafío y monedas

Es el único de los tres flujos del sprint que cierra de punta a punta: reserva por HTTP,
liquidación de monedas, vida e ítems, `LIQUIDATION_APPLIED` y `LIQUIDATION_REJECTED`, y Motor
consume las dos respuestas.

| # | Punto | Estado | Detalle |
|---|---|---|---|
| D1 | Tabla `challenge_settlements` (ficha 14) | **Abierto, a decidir por el dominio de desafíos** | La ficha 14 y R5 de `CLAUDE.md` siguen como riesgo abierto: pasarlo a aceptado es una decisión del dominio de desafíos y se toca en las dos fuentes a la vez. Cubre un caso excepcional: Motor reintenta la reserva de un intento que arrancó sin vida en juego y ya cerró. Lo peor que pasa es que unos ítems quedan `RESERVED` en un intento muerto; no se mueven monedas ni vidas. Los cierres duplicados ya los frena `requireNotAlreadySettled`, aislado en un método para cambiar solo su interior cuando llegue la tabla. Ver [la ficha 14](../known-cross-module-failures.md). |
| D2 | Un solo ítem equipado por verbo/efecto | **Actualizado para equipamiento por fila (2026-11-03)** | La reserva toma como máximo un ítem por efecto. Equipar rechaza otra instancia del mismo efecto en la misma fila con `DUPLICATE_EFFECT_IN_ROW`; en filas distintas se admiten ambas. Ver `CLAUDE.md` y `docs/accounting-modelo.md`, 4.b.b.b, punto 9. |
| D3 | Issue #188 (filtro de ítems de Motor, G09-HU43) | **Implementado; falta la prueba integrada** | Nombres `items_allowed`, `allowed_effects` y `max_items` confirmados por Motor en la #188 (2026-10-10) e implementados de su lado en tpi-engine-challenge#167 (mergeada el 2026-10-10). Falta probarlo contra un Gateway real después del deploy. |
| D4 | Motivos de rechazo de la reserva | **Propuesto** | `CHALLENGE_ALREADY_RESOLVED`, `RESERVATION_IN_PROGRESS` e `INVALID_REQUEST` están implementados y probados, pero Motor no confirmó el texto exacto. Se confirma junto con D3. |
| D5 | `NO_EXAMS` | **Decisión abierta** | Los ítems con ese alcance nunca se reservan: el contrato de Motor no dice si un desafío es examen (`content_type` es otra clasificación). Hoy un ítem `NO_EXAMS` no sirve. No es un error de Accounting. |
| D6 | Aislamiento de la liquidación y la anulación | **Riesgo aceptado** | La reserva corre en READ COMMITTED a propósito (#55); `ChallengeResolutionServiceImpl` no fija aislamiento, así que puede tener la misma carrera de "bloquear y después leer". No se cambia ahora: es el único flujo que anda de punta a punta y el cambio es demasiado cerca del corte. Pasa al Sprint 3, junto con H2. |
| D7 | PR #184 (corrección de contrato de Motor y Roadmap, en draft) | **Pendiente de Flor** | Es de este sprint: corrige afirmaciones que hoy están mal en `CLAUDE.md`, el modelo y el AsyncAPI. Tiene que salir de draft y mergearse antes del corte, con el ok de Flor. |
| D8 | Intento nunca reservado o de otro alumno, y Motor que nunca cierra un intento (fichas 11 y 13) | **Riesgo aceptado** | Ya figuran como asumidos en el catálogo. Criterio del equipo: no proyectar los intentos de Motor en Accounting, ni agregar un TTL propio a los life holds. |
| D9 | `app.coins.reversal-handler.enabled=false` | **Decisión vigente** | Apagado a propósito hasta que el PRD lo pida (decisión 2026-10-08, en `CLAUDE.md`). Se actualizó el comentario de `application.properties`, que citaba la issue #136 como si siguiera abierta. Mientras esté en `false`, la reversión de ADMIN por Kafka no funciona. |

## 3. Qué queda para el Sprint 3

- **Holds:** subastas (`HOLD_INCREASE_REQUESTED` probado E2E, las preguntas de Mercado de H9 y
  decidir si `releaseHoldsByOrder` se implementa) y `@Version` en `coin_holds`.
  **Actualización 2026-10-23:** resuelto en el Sprint 3. Mercado confirmó los motivos de H7 y el
  payload de `HOLD_INCREASED` en tpi-market#200 (2026-10-18); `@Version` está en `coin_holds` desde
  `V20261017002106` (H8); `releaseHoldsByOrder` no se implementa, porque la cancelación libera por
  postor (tpi-market#261). Estado vigente en `coin-holds-reference.md`, sección 6.
  La carrera con la baja (H2) está resuelta (#251) y el cálculo único de `reservedBalance`,
  también (#240).
- **Desafíos:** `challenge_settlements` (a decidir por el dominio de desafíos), un ítem por efecto (con Juli), el aislamiento de
  la liquidación (D6) y la prueba integrada del filtro de ítems (#188).
