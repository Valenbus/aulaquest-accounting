# Runbook: probar una compra real con Mercado en la mesh

Guía para hacer una compra directa de punta a punta en la plataforma, con Mercado real, y dejarla
documentada. Corresponde a la HU57 (T03: probar la compra; T05: documentar el recorrido). Las
secciones 5 y 6 hacen lo mismo con una subasta y con una meta colectiva: la prueba es la HU104 T06
y este runbook, la HU104 T08. Usan los mismos requisitos, la misma forma de mirar y el mismo cierre,
así que conviene hacer primero la compra directa.

> **Estado (2026-10-21).** Mercado ya no bloquea la compra directa ni la meta colectiva:
> 2026-P4-BE/tpi-market#132 se cerró el 2026-10-13 con sus PR #179 (`ITEM_CONFIRMED` con
> `max_charges`, el alcance plano y el `order_id`), #186 (todo el contrato en snake_case) y #188
> (cuenta inactiva como `ITEM_CREDIT_FAILED`). Lo que falta es la mesh: los secretos del equipo,
> quién tiene la instancia y confirmar que el Mercado desplegado ahí ya tiene esos PR (si no, cada
> compra termina en `market.events.DLT`). La **subasta** (sección 5) todavía no se puede probar con
> Mercado real: en su `develop` (`5b63d2ea`, 2026-10-22) la subasta se lanza, se consulta, se
> cancela (una abierta pide un `AUCTION_CANCELLED` por postor) y se cierra al vencer (queda desierta
> o pasa a evaluar al ganador, sin pedir todavía la confirmación de su hold), y ya recibe nuestras
> respuestas de hold para una puja (US-11436, por ahora solo las registra), pero todavía no hay
> forma de ofertar ni de retirar una oferta.

## 1. Requisitos

### Del lado de Mercado

- [ ] Una versión de Mercado desplegada en la mesh que incluya sus PR #179, #186 y #188:
      `ITEM_CONFIRMED` con `max_charges` (entero mayor o igual a 1) y, opcional,
      `applicable_challenge_scope`, en la forma plana, todo en snake_case. Una compra sin `max_charges` no se acredita.
- [ ] Preguntarle a Mercado si el flag `market.events.item-confirmed.enabled` sigue existiendo
      de su lado: en Accounting ya no existe y esta guía no lo exige.

### Del lado de Accounting

- [ ] Desplegado en la mesh con el skill `/preparar-plataforma`. **Una sola instancia a la vez**:
      si otra persona del equipo la tiene levantada, coordinar antes.
- [ ] Flags prendidos en la plataforma:
  - `app.holds.commands.enabled=true` (los comandos de Mercado);
  - `app.inventory.writer.enabled=true` (la acreditación del ítem);
  - `accounting.messaging.consumers-enabled=true` (el listener común; apagado en el repo, prendido
    en la plataforma: confirmarlo).
- [ ] Con las métricas y la auditoría de holds (fila "Holds de monedas" del dashboard), para seguir
      la compra.

### Datos de prueba

- [ ] Un alumno matriculado en un curso: la cuenta se abre sola con el `STUDENT_ENROLLED` de Cursos.
- [ ] **Monedas suficientes en esa cuenta.** No hay un endpoint para cargar saldo: las monedas
      salen de aprobar desafíos. Acordar con el equipo cómo conseguir un alumno con saldo en la mesh
      antes de empezar; no cargar saldo a mano en la base.
- [ ] Un ítem a la venta en Mercado, con stock y con un precio menor o igual al saldo del alumno.
- [ ] Coordinar con quien lleva el ledger de monedas la verificación del asiento de débito
      (HU57 T04), para hacerla con la misma compra.

## 2. La prueba

Se dispara una compra directa desde Mercado (su front o su API) y se sigue el orden de su saga
(orden C: reservar, acreditar y recién después confirmar):

| Paso | Mensaje | Qué tiene que pasar en Accounting |
|---|---|---|
| 1 | `HOLD_CREATE_REQUESTED` → `HOLD_CREATED` | hold `PENDING`, `reservedBalance` sube en el monto, `expiresAt` = ahora + 300 s |
| 2 | `ITEM_CONFIRMED` → `ITEM_CREDITED` | el ítem aparece en el inventario como `AVAILABLE`, con sus cargas |
| 3 | `HOLD_CONFIRM_REQUESTED` → `HOLD_CONFIRMED` | `totalBalance` y `reservedBalance` bajan en el monto, asiento `DIRECT_PURCHASE_DEBIT`, `BALANCE_DEBITED` y hold `COMMITTED` |

**Tiempo:** los tres pasos tienen que terminar antes de los 300 s del hold. Si no, el job lo vence
(`HOLD_EXPIRED`) y el confirm recibe `HOLD_REJECTED` con `INVALID_HOLD_STATE`.

## 3. Qué mirar

- **Grafana, fila "Holds de monedas":** en "Comandos de Mercado", un `create applied` y un
  `confirm applied`; en "Comandos rechazados por motivo", nada.
- **Auditoría (`accounting.audit`):** una línea `HOLD_CREATE` y una `HOLD_CONFIRM` con
  `result=SUCCESS`, más la del ítem acreditado. Anotar el `eventId` y el `holdId`.
- **Base** (consultas de solo lectura de `docs/runbooks/coin-holds.md`): el hold en `COMMITTED` y
  ninguna cuenta con `reservedBalance` descuadrado.
- **DLT:** `market.events.DLT` y `accounting.events.DLT` sin mensajes nuevos.

Si algo falla, el diagnóstico está en `docs/runbooks/coin-holds.md` (casos 1 y 5) y en
`docs/known-purchase-failures.md` (casos 1 a 5).

## 4. Cerrar

- [ ] Documentar el recorrido en la doc de holds (`docs/app_doc/coin-holds-reference.md`): fecha,
      los `eventId` y el `holdId` de la compra, y lo que se vio en cada paso de la tabla de arriba.
- [ ] Pasar las fichas 1 y 2 de `docs/known-purchase-failures.md` a "Implementado" y actualizar el
      cierre del sprint.
- [ ] En Taiga: desbloquear y cerrar HU57 T03 y T05.

## 5. Subasta

Una subasta con dos alumnos del mismo curso: uno gana y el otro pierde. El contrato completo está en
`docs/propuestas/subastas-holds.md`; esta sección es solo la prueba.

### Requisitos propios

- [ ] Los de la sección 1, con **dos alumnos** matriculados en el mismo curso y con monedas.
- [ ] Una subasta abierta en Mercado, con un ítem en stock y un cierre corto (unos minutos), para no
      esperar días.
- [ ] Del lado de Mercado, su flujo de ofertas implementado y prendido en la plataforma. **Hoy
      bloqueado:** Mercado (`develop` `5b63d2ea`, 2026-10-22) lanza, consulta y cancela subastas,
      cierra las vencidas (desierta o a evaluar al ganador, sin pedir todavía
      `HOLD_CONFIRM_REQUESTED`) y ya recibe `HOLD_CREATED`, `HOLD_INCREASED`, `HOLD_CONFIRMED`,
      `HOLD_RELEASED`, `HOLD_EXPIRED` y `HOLD_REJECTED` de una puja (US-11436, por ahora solo los
      registra; aplicarlos a la puja es su #8412), pero todavía no tiene el endpoint para ofertar
      ni el retiro de una oferta (sus tareas de puja del Sprint 3 de G11). Sin ofertas no hay holds
      que cancelar ni confirmar. Hasta que lo haga,
      esta prueba solo se puede hacer mandando los comandos a mano a `accounting.events`.
- [ ] Confirmar con Mercado que su `ttl_seconds` no pasa del tope de la organización
      (`t08.holds.auction_max_ttl_seconds`, 16 días de fábrica): más que eso se rechaza con
      `INVALID_TTL`.

### La prueba

Cada postor tiene **un solo hold por subasta**, con `order_id` = el id de la subasta. Mercado manda
los comandos y Accounting contesta con la key `studentId:courseId` de cada postor.

| Paso | Mensaje | Qué tiene que pasar en Accounting |
|---|---|---|
| 1 | Alumno A oferta: `HOLD_CREATE_REQUESTED` (`AUCTION_BID`, `ttl_seconds`) → `HOLD_CREATED` | hold `PENDING` de A; su `reservedBalance` sube en la oferta; `expiresAt` = ahora + `ttl_seconds` |
| 2 | Alumno B oferta más: lo mismo → `HOLD_CREATED` | hold `PENDING` de B, con el mismo `order_id` que el de A |
| 3 | A mejora: `HOLD_INCREASE_REQUESTED` con el **total nuevo** → `HOLD_INCREASED` | el hold de A pasa al total nuevo; `reservedBalance` sube solo la diferencia; `expiresAt` **no cambia** |
| 4 | Cierre: confirm del ganador (A), `HOLD_CONFIRM_REQUESTED` → `HOLD_CONFIRMED` | `totalBalance` y `reservedBalance` de A bajan en el total; asiento `AUCTION_WIN_DEBIT`; `BALANCE_DEBITED`; hold `COMMITTED` |
| 5 | Cierre: release del perdedor (B), `HOLD_RELEASE_REQUESTED` con `AUCTION_LOST` → `HOLD_RELEASED` | `reservedBalance` de B baja en el monto de su oferta (a 0 si no tiene otros holds); hold `RELEASED`; **ningún asiento** |
| 6 | Entrega: `ITEM_CONFIRMED` de A → `ITEM_CREDITED` | el ítem en el inventario de A |

**Variantes**, cada una en una subasta nueva:

- **Cancelación:** en lugar de los pasos 4 y 5, un `HOLD_RELEASE_REQUESTED` con `AUCTION_CANCELLED`
  **por cada postor**. Accounting no libera por orden: si Mercado manda uno solo, el otro hold queda
  `PENDING` hasta que vence.
- **Retiro de una oferta** (`AUCTION_BID_WITHDRAWN`, DEC-032 de Mercado en tpi-market#200): B manda
  `HOLD_RELEASE_REQUESTED` con ese motivo → `HOLD_RELEASED`. Si después B vuelve a ofertar en la misma
  subasta, recibe `HOLD_REJECTED` con `HOLD_ALREADY_EXISTS`: no hay reingreso. Mercado todavía no
  implementa el retiro, así que esta variante también va a mano.
- **Extensión del cierre:** `HOLD_EXPIRY_EXTEND_REQUESTED` con `order_id`, `course_id` y
  `new_expires_at` → `HOLDS_EXPIRY_EXTENDED` con **key `course_id:order_id`** y la lista de holds
  extendidos (un rechazo, `HOLD_REJECTED`, sale con la misma key). Solo mueve los holds `PENDING`
  **sin vencer**: uno ya vencido no se extiende. Nunca acorta: una fecha anterior al vencimiento de
  algún hold se rechaza entera con `INVALID_TTL`.

**Tiempo:** el confirm del paso 4 tiene que llegar antes del `expiresAt` del hold. Un hold vencido
se rechaza con `INVALID_HOLD_STATE` aunque el job todavía no lo haya liberado.

### Qué mirar

- **Grafana, fila "Holds de monedas":** dos `create applied`, un `increase applied`, un
  `confirm applied` y un `release applied` (y un `expiry_extend applied` si se probó la extensión);
  en "Comandos rechazados por motivo", nada, salvo el `hold_already_exists` buscado en la variante
  del retiro (Grafana muestra el motivo en minúsculas).
- **Auditoría:** una línea por comando (`HOLD_CREATE`, `HOLD_INCREASE`, `HOLD_CONFIRM`,
  `HOLD_RELEASE` y `HOLD_EXPIRY_EXTEND`) con `result=SUCCESS`. Anotar el `order_id` y los dos
  `holdId`.
- **Base:** el hold de A en `COMMITTED`, el de B en `RELEASED` con su motivo, y un solo asiento
  `AUCTION_WIN_DEBIT` en `coins_ledgers` para la subasta.
- **DLT:** `market.events.DLT` (por el `ITEM_CONFIRMED` del paso 6) y `accounting.events.DLT` sin
  mensajes nuevos.

## 6. Meta colectiva

Tres alumnos del mismo curso juntan monedas para un mismo ítem. Cada aporte es un hold
`COLLECTIVE_PURCHASE` de su alumno, todos con el mismo `order_id` (el `goal_ref` de la meta), y la
meta se cobra en un solo lote.

### Requisitos propios

- [ ] Los de la sección 1, con **tres alumnos** matriculados en el mismo curso y con monedas.
- [ ] `app.holds.collective.enabled=true` en la plataforma. Viene prendido desde la #330; si alguien
      lo apagó, el cobro en lote no se atiende.
- [ ] Una meta abierta en Mercado con un cierre corto. Su `ttl_seconds` no pasa del tope de la
      organización (`t08.holds.collective_max_ttl_seconds`, 63 días de fábrica): más que eso se rechaza
      con `INVALID_TTL`.
- [ ] Quién lleva el cobro en lote (Aylen) avisado, para mirar juntos la respuesta del lote.

### La prueba

| Paso | Mensaje | Qué tiene que pasar en Accounting |
|---|---|---|
| 1 | Aporte de cada alumno: `HOLD_CREATE_REQUESTED` (`COLLECTIVE_PURCHASE`, `ttl_seconds`) → `HOLD_CREATED` | un hold `PENDING` por alumno, con el mismo `order_id`; cada `reservedBalance` sube en su aporte |
| 2 | Un alumno aumenta: `HOLD_INCREASE_REQUESTED` con el total nuevo → `HOLD_INCREASED` | su hold pasa al total nuevo; solo la diferencia se reserva |
| 3 | (Opcional) Mercado extiende la meta: `HOLD_EXPIRY_EXTEND_REQUESTED` → `HOLDS_EXPIRY_EXTENDED` con key `course_id:order_id` | los holds `PENDING` sin vencer con el vencimiento nuevo (los tres, si ninguno venció); saldos sin cambios |
| 4 | Meta cumplida: `COLLECTIVE_PURCHASE_CONFIRM_REQUESTED` con `expected_hold_ids`, `expected_total_amount` y `settlement = GOAL_REACHED` → `COLLECTIVE_PURCHASE_CONFIRMED` con key `course_id:order_id` | los tres holds `COMMITTED` **en una sola transacción**; un asiento `COLLECTIVE_PURCHASE_DEBIT` y un `BALANCE_DEBITED` por alumno |
| 5 | Entrega del ítem a quien corresponda según Mercado: `ITEM_CONFIRMED` → `ITEM_CREDITED` | el ítem en el inventario de ese alumno |

Un `HOLD_CONFIRM_REQUESTED` suelto sobre un aporte se rechaza con `INVALID_ORDER_TYPE`: una meta se
cobra solo en lote.

**Variantes**, cada una en una meta nueva:

- **Lote que no coincide:** un `expected_total_amount` distinto de la suma de los holds listados
  (por ejemplo, un `expected_hold_ids` al que le falta un aporte, dejando el total de los tres) se
  rechaza entero con `COLLECTIVE_PURCHASE_REJECTED` y `HOLD_SET_MISMATCH`. Nadie paga y los tres
  holds siguen `PENDING`; Mercado puede corregir y reintentar con otro `event_id`. Ojo: Accounting
  no compara contra los demás aportes de la orden, así que si se omite un id **y** el total baja a
  la suma de los otros dos, cobra esos dos y responde `COLLECTIVE_PURCHASE_CONFIRMED`.
- **Lote ya cobrado, pedido otra vez:** en una meta nueva a la que ya se le hicieron los pasos 1
  a 4 (una recién creada no está cobrada y da otro resultado), el mismo lote (mismos
  `expected_hold_ids`, `expected_total_amount` y `settlement`) con **otro** `event_id` →
  `COLLECTIVE_PURCHASE_CONFIRMED` con los mismos `hold_ids` y el mismo total del primer cobro, un
  `event_id` nuevo y el `correlation_id` de este comando. No se cobra nada otra vez: ningún asiento
  ni `BALANCE_DEBITED` nuevo, y una línea `COLLECTIVE_PURCHASE_CONFIRM` con `result=DUPLICATE` y
  `reason=ALREADY_CHARGED`. Si el lote difiere del primer cobro (otros holds, otro total u otro
  `settlement`), no es un reenvío: se rechaza con `HOLD_SET_MISMATCH`.
- **Meta fallida con pérdida:** `settlement = GOAL_FORFEITED` cobra igual, con asientos
  `COLLECTIVE_FORFEIT_DEBIT` (el profesor configuró que las monedas se pierden).
- **Meta fallida con devolución:** un `HOLD_RELEASE_REQUESTED` por aporte con
  `COLLECTIVE_GOAL_NOT_REACHED` → `HOLD_RELEASED`, sin asiento. Con la meta cancelada, el motivo es
  `COLLECTIVE_CANCELLED`, y con un aporte que llegó tarde, `COLLECTIVE_LATE_CONTRIBUTION`.

**Tiempo:** un aporte vencido no se cobra aunque siga `PENDING`: el lote entero se rechaza con
`HOLD_SET_MISMATCH` antes de cobrar a nadie.

### Qué mirar

- **Grafana, fila "Holds de monedas":** tres `create applied`, un `increase applied` y, si se
  extendió la meta, un `expiry_extend applied`.
- **Auditoría:** las líneas de cada aporte y **una sola** `COLLECTIVE_PURCHASE_CONFIRM` para el lote,
  con `settlement`, la cantidad de aportes y el monto (nunca la lista de holds).
- **Base:** los tres holds en `COMMITTED` y tres asientos `COLLECTIVE_PURCHASE_DEBIT` con el mismo
  `source_reference_id` (el `order_id` de la meta). En un rechazo, ningún asiento.
- **DLT:** `market.events.DLT` (por el `ITEM_CONFIRMED` del paso 5) y `accounting.events.DLT` sin
  mensajes nuevos.

## 7. Cerrar la subasta y la meta

- [ ] Documentar las dos pruebas en `docs/app_doc/coin-holds-reference.md`, como la compra directa:
      fecha, `order_id`, los `holdId` y lo que se vio en cada paso.
- [ ] En Taiga: cerrar HU104 T06, la prueba en la mesh. La subasta queda afuera hasta que Mercado
      implemente las ofertas; si T06 se cierra antes, anotarlo en la tarea.
