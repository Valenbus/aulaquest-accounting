# Persona 5 — Inventario: estados, flujos, permisos y decisiones

Referencia del módulo de ítems de Accounting (`inventory_items`). Resume cómo vive un ítem desde que se compra hasta que se
consume, qué contratos tiene con otros equipos y qué decisiones están tomadas. No duplica el modelo (`docs/accounting-modelo.md`)
ni el CLAUDE.md: manda lo que dicen ellos, y este documento los ordena para quien integra.

Estado al 2026-11-07. Lo que depende de un PR abierto va marcado con su número.

> **Complemento:** [`inventory-reference.md`](inventory-reference.md) reúne lo que acá está repartido: qué fila escribe cada transición,
> qué sale de cada hecho (tablas, eventos, auditoría, métricas), el registro `inventory_item_transitions` con consultas de ejemplo, y
> **cómo se prueba todo**, con la evidencia de las mutaciones.

## 1. Qué es y qué no es

- Accounting guarda **instancias** que un alumno ya compró: una fila por unidad, por cuenta (alumno + curso).
- **No define el catálogo** ni los efectos de los ítems: eso es de Mercado. Recibe los valores ya resueltos (cargas, alcance, efecto)
  y los valida y registra.
- **No aplica el efecto** de un ítem sobre XP o monedas: eso lo hace Motor. Accounting solo decide qué ítems se reservan y cuáles se gastan.
- Cuatro flags con valores distintos por defecto. `app.inventory.writer.enabled` (altas, equipar, reserva y consumo) viene **encendido**.
  `app.inventory.queries.enabled` (las consultas HTTP) viene **apagado** en el archivo base y lo prenden los perfiles `dev` y
  `prod` (desde el 2026-10-10: la plataforma corre con `prod` y sin ese flag no expone ninguna ruta de inventario, y
  `equip-summary` es el contrato HTTP de Roadmap y de Mercado; ver `docs/app_doc/persona-8-handoff.md`).
  `app.inventory.equipment.enabled` (el `PUT .../items/equipped`) viene **encendido en todos los perfiles**, porque con el opt-in por
  perfil la ruta no existiría en la plataforma. Por eso el proveedor de identidad carga con **cualquiera** de los dos últimos flags: lo
  usan las dos rutas y no comparten uno (`InventoryEquipmentConfigTest`). `app.inventory.equip.require-confirmed-purchase` viene
  **encendido** en el código (no figura en `application.properties`): sin él, un ítem se equipa sin esperar el cobro (ver 4.2). Los consumers de Kafka, además, necesitan
  `accounting.messaging.consumers-enabled` (apagado en el archivo base, encendido en la plataforma).

## 2. Estados e invariantes

```
        compra             equipar (en una fila)     reserva (inicio del desafío)
  (ITEM_CONFIRMED) ──► AVAILABLE ◄──────► EQUIPPED ───────────────────────► RESERVED
                          │   desequipar     ▲                                  │
                          │                  └── sin gastar / con cargas ◄──────┤
                          │                      que quedan (a su fila)         ▼
                          │                               última carga gastada ──► CONSUMED (terminal)
                          └──(boost por tiempo vencido, job)──────────────────────► CONSUMED

  AVAILABLE o EQUIPPED ──(la compra no se completó)──► REVOKED (terminal)
```

| Transición | Quién la dispara | Condición | Resultado |
|---|---|---|---|
| `AVAILABLE → EQUIPPED` | Equipar: `PUT .../accounts/me/items/equipped` (selección completa) o el comando de Kafka, que hoy no tiene productor | Cuenta activa; el ítem es del alumno, está `AVAILABLE`, el hold de su orden está `COMMITTED` y su alcance admite la fila (`row`). Un boost por tiempo vencido se rechaza con `ITEM_EXPIRED` | `EQUIPPED`, con `equipped_row` |
| `EQUIPPED → AVAILABLE` | Desequipar (el ítem no viene en la selección) | El ítem está `EQUIPPED` | `AVAILABLE`, sin fila |
| `EQUIPPED → EQUIPPED` (otra fila) | `PUT .../accounts/me/items/equipped` con el ítem en otra fila | Su alcance admite la fila nueva y no hay otro del mismo efecto en ella | `EQUIPPED`, con la `equipped_row` nueva |
| `EQUIPPED → RESERVED` | Reserva al iniciar un desafío | Su fila entra en el desafío: la del `content_type`, o `EXERCISES_ONLY` si no es examen | `RESERVED`, con `reserved_challenge_id`; conserva la fila |
| `RESERVED → CONSUMED` | Liquidación del intento | Se gasta su última carga | `CONSUMED`, con `consumed_challenge_id` |
| `RESERVED → EQUIPPED` | Liquidación, anulación o liberación de una reserva trabada o técnica | No se gasta, o se gasta una carga y quedan más (decisión 2026-10-27) | `EQUIPPED` en su misma fila; sin fila, `AVAILABLE` |
| `RESERVED → AVAILABLE` | Baja de cuenta | Siempre | `AVAILABLE` |
| `AVAILABLE` o `EQUIPPED → CONSUMED` | `InventoryExpirationScheduler` | Boost por tiempo con `expires_datetime` vencido | `CONSUMED`, sin desafío, transición `EXPIRED` |
| `AVAILABLE` o `EQUIPPED → REVOKED` | Revocación (`ITEM_REVOKE_REQUESTED`, Mercado) | La compra no se completó y el ítem no se usó | `REVOKED`, terminal |

La reversión de un intento y la rectificación de nota devuelven una carga y dejan un ítem `CONSUMED` en `AVAILABLE`
(`CHARGE_RESTORED` y `RECTIFICATION_RESTORED`). La rectificación también puede gastar una carga de un escudo `AVAILABLE`, `EQUIPPED`
o `RESERVED` por otro intento (`RECTIFICATION_SPENT`). El detalle de esos casos está en `CLAUDE.md`, "Holds e inventario".

Cualquier otro salto es inválido. Un ítem que no está en el estado esperado, o cuyo id no existe, se rechaza (`ITEM_NOT_AVAILABLE`) y uno que es de otra
cuenta también (`ITEM_NOT_OWNED_BY_STUDENT`); no es un error, sale dentro de la respuesta. Equipar sobre una cuenta inactiva
no devuelve un rechazo: lanza `AccountInactiveException`. Equipar un ítem cuya compra no está confirmada se rechaza con
`PURCHASE_NOT_CONFIRMED` (ver 4.2).

**Invariantes**, además chequeadas por la base (`CHECK` en `inventory_items`):
- Un ítem tiene cargas (`max_charges` y `remaining_uses`) o una duración (boost por tiempo, con los dos en `NULL`), nunca las dos
  (`chk_inventory_items_charges_or_duration`).
- `max_charges > 0`: el techo con el que nace la instancia.
- `0 <= remaining_uses <= max_charges`.
- `reserved_challenge_id` tiene valor **si y solo si** el estado es `RESERVED`.
- `consumed_challenge_id` tiene valor **si y solo si** el estado es `CONSUMED`, y entonces `remaining_uses = 0`. Excepción: un
  boost por tiempo que vence por el job queda `CONSUMED` sin `consumed_challenge_id`.
- `equipped_row` tiene valor solo en `EQUIPPED` y `RESERVED` (`chk_inventory_items_equipped_row`).

La base no impide un ítem con `remaining_uses = 0` en un estado distinto de `CONSUMED`; solo el código lo evita. Si aparece uno, es un
dato roto nuestro (ver la sección 7).

## 3. Cargas múltiples: la decisión

Cada instancia nace con `remaining_uses = max_charges`. Gastar el ítem consume **una** carga:
- si quedan cargas, vuelve a `EQUIPPED` en su misma fila (por ejemplo, un escudo de 2 cargas queda con 1 y sigue listo para el
  próximo desafío);
- solo cuando llega a 0 pasa a `CONSUMED`, que es terminal.

**Por qué:** el contador es lo único que dice cuánto vale lo que el alumno compró. Marcar `CONSUMED` al primer uso le quitaría cargas
pagadas. `CONSUMED` exige `remaining_uses = 0` para que el estado terminal y el contador no se contradigan.

## 4. Flujos

### 4.1 Compra: `ITEM_CONFIRMED` (Mercado, `market.events`)
- Crea una instancia `AVAILABLE` con `max_charges` y `applicable_challenge_scope` **tal como vienen en el payload**. Se acepta cualquier
  `catalogItemId`: Accounting no lleva catálogo propio.
- Va al DLT, sin reintentos y antes de registrar la idempotencia, un `maxCharges` ausente o nulo (salvo un ítem por tiempo, que se responde con `ITEM_CREDIT_FAILED`; uno menor que 1 también se responde con `ITEM_CREDIT_FAILED`, `INVALID_ITEM`), o un scope que no esté en
  `ALL`, `THEORETICAL_ONLY` o `PRACTICAL_ONLY` (`NO_EXAMS` ya no existe, tpi-market#352). Un campo desconocido se ignora (PR #162, mergeada). Con el PR #172
  (mergeada) también va al DLT un `orderId` ausente, nulo, vacío o que no sea un UUID canónico (desde HU110 T06; antes se aceptaba cualquier texto de hasta 36 caracteres, incluso un número). Mercado confirmó en tpi-market#209 que es siempre el UUID `order_ref`.
- Un scope ausente o `null` no se acredita: se responde `ITEM_CREDIT_FAILED` con `INVALID_ITEM` (obligatorio desde el 2026-11-07, también en los boosts, tpi-market#379). `usable_in_exams` es un booleano obligatorio con la misma regla.
- `consumption_rule` (#148) se guarda por unidad: `ALWAYS_CONSUME`, `CONSUME_ON_PASS_ONLY` o `NULL` (ausente o `null`, que se lee como
  `ALWAYS_CONSUME`). Cualquier otro valor, texto o no, se responde `ITEM_CREDIT_FAILED` con `INVALID_ITEM`, nunca DLT.
- Idempotencia por `eventId`; un repetido se descarta. Publica `ITEM_CREDITED` en el mismo commit (outbox).
- **Una orden se acredita una sola vez por cuenta** (issue #210): con otro `eventId` pero la misma orden no se crea un segundo ítem y se
  responde con el `ITEM_CREDITED` de la instancia que ya existe. Si la orden ya tenía otro ítem de catálogo, no se acredita y queda un
  log `CRITICAL`. La red de seguridad en la base es el índice único `uq_inventory_items_account_order` (cuenta y orden).
- `orderId` tiene que ser un UUID canónico (ver más arriba); un número o cualquier otro texto va al DLT.
- La cuenta tiene que existir y estar activa. Si no, se responde `ITEM_CREDIT_FAILED` con `ACCOUNT_NOT_FOUND` o `ACCOUNT_INACTIVE`, sin reintentos ni DLT. La orden se busca antes de mirar si está activa, como en la compra de vidas: una orden ya acreditada recibe su `ITEM_CREDITED` también después de la baja (#521, INV-03). Si la orden ya tenía otro ítem de catálogo, se responde `ORDER_ITEM_MISMATCH` (#521, INV-02).
- Cuando no se puede acreditar por un motivo de negocio, Accounting responde `ITEM_CREDIT_FAILED` en `accounting.events` (key `student_id:course_id`) en vez de mandar el mensaje al DLT. Payload: `student_id`, `course_id`, `source_reference_id` (la orden, igual que en `ITEM_CREDITED`), `reason` y `message`. Motivos: `ACCOUNT_NOT_FOUND`, `ACCOUNT_INACTIVE`, `INVALID_ITEM` (nombre, tipo, efecto o id de catálogo vacío o más largo que la columna, cargas menores que 1, `order_id` de más de 36 caracteres o scope fuera de la lista; por Kafka las cargas menores que 1 se responden así, y el `order_id` largo y el scope desconocido llegan antes al DLT, así que esos dos solo los alcanza quien llama al handler directo) y `UNSUPPORTED_ITEM_MODE` (ítem por tiempo: `max_charges` nulo con `duration_minutes`).
- La respuesta es idempotente: un reenvío del mismo `ITEM_CONFIRMED` deja un solo `ITEM_CREDIT_FAILED`. Desde el 2026-11-21 (#521, MSG-05) el `eventId` de entrada queda registrado como procesado en la misma transacción de la respuesta: el mismo mensaje reentregado se descarta sin otra respuesta y nunca acredita, aunque la causa se haya arreglado (por ejemplo, la cuenta se reactivó). Antes se volvía a evaluar, pero Mercado cancela la orden y libera el hold apenas lee el fallo, así que una reentrega dejaba al alumno con el ítem y con las monedas.
- Una falla técnica (la base caída, por ejemplo) sube y se reintenta como siempre: 3 intentos y DLT. Un mensaje sin `student_id`, `course_id` u `order_id` no se puede responder y sigue ese mismo camino.
- Deja una línea de auditoría `ITEM_CREDITED` con `result=REJECTED` y `reason`, y suma a `accounting_inventory_credit_total{result="rejected"}`.

### 4.2 Equipar y desequipar

Dos caminos sobre la misma tabla. **El vivo es el HTTP**: el de Kafka no tiene publicador.

- **HTTP (el que se usa):** `PUT .../courses/{courseId}/accounts/me/items/equipped`, rol `STUDENT`, implementado el 2026-10-10. El cuerpo
  es la **selección completa**, así que una llamada equipa y desequipa y repetirla no cambia nada. No publica ningún evento. Entra por
  `replaceEquippedSelection`, un método propio: no reusa el caso de uso del comando, que existe solo para construir el evento de
  respuesta. Corre en **READ COMMITTED**, por lo mismo que la reserva de desafío (ver 4.3). Desde el 2026-10-25 cada ítem
  va con su fila de la mochila (`row`), que se guarda en `equipped_row` y decide en qué desafíos lo reserva Accounting.
  Detalle y respuesta en `accounting-modelo.md`, 4.b.b.a.
- **Kafka (camino alternativo, sin publicador):** `ITEM_EQUIP_REQUESTED` e `ITEM_UNEQUIP_REQUESTED` en `accounting.events`, con
  `studentId`, `courseId` e `itemInstanceIds`. La respuesta es `ITEM_EQUIP_RESULT` / `ITEM_UNEQUIP_RESULT`, con `correlationId` igual al
  `eventId` del comando. **Roadmap dejó de publicar estos comandos** (redefinió su alcance el 30/09: "Roadmap no compra ni equipa",
  tpi-roadmap#112). El consumidor sigue vivo y probado y no se borra.
- Los dos **bloquean la cuenta** (`SELECT ... FOR UPDATE`) aunque solo cambien ítems, para mantener un único orden de bloqueos.
- Los dos procesan cada ítem por separado: los que no se pueden pasar se informan en `rejected` y no frenan a los demás.
- **Solo se equipa un ítem cuya compra está confirmada.** Mercado acredita el ítem antes de pedir la confirmación del cobro, así que entre
  `ITEM_CREDITED` y `HOLD_CONFIRMED` el ítem existe pero no está pagado. Al equipar (en los dos caminos) se lee el hold de la orden de ese
  ítem (`coin_holds`, cuenta y `order_id`): solo con el hold `COMMITTED` se equipa. Con el hold `PENDING` o `RELEASED`, o sin hold, el ítem
  se informa en `rejected` con `PURCHASE_NOT_CONFIRMED` y queda `AVAILABLE`. Como la reserva de un desafío solo toma ítems `EQUIPPED`, un
  ítem sin pagar no entra a un desafío. Desequipar no cambia. La lectura es de solo lectura y no toma ningún lock de holds.
- **Primer deploy:** no hay backfill. Un ítem que ya estaba `EQUIPPED` cuando se activa la regla, con el hold de su orden sin `COMMITTED`,
  sigue equipado y puede reservarse. Para el primer deploy: mirar los `WARN` "without a coin hold", hacer una compra y, si el `order_id` del
  ítem no coincide con el del hold, apagar `app.inventory.equip.require-confirmed-purchase`.
- **Interruptor:** `app.inventory.equip.require-confirmed-purchase` (por defecto `true`). En `false` toda compra cuenta como confirmada.
  Sirve para volver atrás la regla sin cambiar código si el `order_id` del ítem deja de coincidir con el del hold; los tests lo apagan y
  `InventoryEquipAfterPurchaseConfirmedMySqlIntegrationTest` lo prende.
- **Difieren en tres respuestas,** porque el HTTP contesta sobre una selección y el comando sobre una orden: un id que no es de la cuenta
  es `ITEM_NOT_OWNED_BY_STUDENT` por HTTP (sin ir a la base) y `ITEM_NOT_AVAILABLE` por Kafka si tampoco existe; un id ya `EQUIPPED` y
  listado queda en `equipped` por HTTP y se rechaza por Kafka; y desequipar algo que no estaba equipado se rechaza por Kafka y por HTTP
  simplemente se omite.

### 4.3 Reserva al iniciar un desafío (`POST .../challenge-reservations`)
- Reserva los ítems `EQUIPPED` según `equipped_row`: `PRACTICAL` en desafíos prácticos, `THEORETICAL` en teóricos y
  `ALL_CHALLENGES` en los dos. El alcance limita qué fila puede elegirse al equipar (`ALL_CHALLENGES` solo con alcance `ALL`).
- En un examen (`is_exam=true`) no se reservan los ítems con `usable_in_exams=false`, en ninguna fila.
- Es idempotente: si el desafío ya tiene ítems reservados, devuelve los mismos.
- **A lo sumo un ítem por efecto** (decisión del equipo del 2026-10-18, aplicada en `ChallengeItemSelector` por el commit `0e79f47b`, 2026-10-19):
  entre varios equipados con el mismo `item_effect` (texto exacto, sin alias) se reserva el que ordena primero (`created_datetime` más antiguo,
  menos `remaining_uses`, `id` menor) y los de otras filas aplicables quedan `EQUIPPED`, sin reservar ni gastar. El tope
  `max_items` del `item_filter` cuenta efectos distintos. Desde el 2026-11-03, `equipItems` y el PUT rechazan otra instancia
  del mismo efecto en la misma fila con `DUPLICATE_EFFECT_IN_ROW`; en filas distintas se admiten ambas.
- Cada ítem reservado deja una fila `RESERVED` en `inventory_item_transitions` (ver `inventory-reference.md`, sección 4).
- Los intentos de recuperación (`LIVES` en Accounting, `RECOVERY` en Motor) no llaman a este endpoint (verificado en el código de Motor,
  `develop` `03020b4`): no reservan vidas ni ítems.

### 4.4 Liquidación (`CHALLENGE_COMPLETED`)
- Solo se gastan los ítems que Motor lista en `active_item` **y** que están `RESERVED` para ese intento en esa cuenta. Un id ajeno se ignora
  y deja una línea de auditoría `ACTIVE_ITEM_NOT_RESERVED`. Los reservados que no se listan vuelven a su fila (`EQUIPPED`).
- **Escudo** (efecto `ABSORB_FAILURE`, no el tipo): se gasta solo si está listado, reservado y el intento es un desaprobado con vida en juego;
  en ese caso conserva la vida. En cualquier otro caso no se gasta y vuelve a su fila con las cargas intactas.
- **Resto de los ítems** (boosts): de los que Motor lista, los decide su `consumption_rule` (#148, Fase 3). `ALWAYS_CONSUME` (o sin
  regla) se gasta apruebe o no; `CONSUME_ON_PASS_ONLY` solo en un aprobado, y en un desaprobado vuelve a su fila con sus cargas
  (`BOOST_KEPT_ATTEMPT_DISAPPROVED`).
- Cada ítem que llega a `CONSUMED` publica `ITEM_CONSUMED`, y cada carga gastada deja además una línea de auditoría `ITEM_CONSUMED` (con las cargas que quedan).
- Cada ítem reservado deja una fila `RESOLVED` en `inventory_item_transitions`, con `charge_spent` y las cargas que quedan; también el que Motor no listó
  (`charge_spent = 0`). Es la fuente de verdad de qué intento gastó cada carga: la línea de auditoría es un log.

### 4.5 Anulación (`CHALLENGE_ABORTED`)
Es una liberación, no una reversión: los ítems `RESERVED` vuelven a su fila (`EQUIPPED`) y no se gasta nada. Si no hay ítems reservados, no hace nada.
Cada ítem liberado deja una fila `RELEASED` en `inventory_item_transitions`.

### 4.6 Baja y reactivación de la cuenta
- La baja pasa los ítems `EQUIPPED` y `RESERVED` a `AVAILABLE` y marca todas las filas inactivas, **en la misma transacción** que la baja.
  Las consultas siguen leyendo una cuenta inactiva.
- Cada ítem `RESERVED` que libera la baja deja una fila `RELEASED` en `inventory_item_transitions`, con el intento que lo tenía reservado.
- Si quedan reservas pendientes (monedas o vidas), la baja se revierte entera, ítems incluidos.
- La reactivación solo vuelve a marcar las filas activas: **no vuelve a equipar** nada. Las cargas no cambian.

### 4.7 Revocación: `ITEM_REVOKE_REQUESTED` (Mercado, `accounting.events`)
Mercado acredita el ítem antes de confirmar el cobro. Si la compra no se completa, pide quitarlo.
- Payload (snake_case): `correlation_id`, `order_id`, `student_id`, `course_id` y `revoke_reason` (hoy `PURCHASE_NOT_COMPLETED`; cualquier
  valor no vacío se acepta y queda en la auditoría). Sin `order_id`, `student_id`, `course_id` o `revoke_reason`, o con un identificador de
  más de 36 caracteres, el mensaje es mal formado y va al DLT.
- Se busca el ítem de esa orden en la cuenta (hay uno solo por cuenta y orden):
  - `AVAILABLE` o `EQUIPPED`: pasa a `REVOKED` y se responde `ITEM_REVOKED` con `revoked_item_count: 1`. Un ítem `EQUIPPED` también se revoca.
  - `REVOKED`, o la orden nunca tuvo ítem, o la cuenta no existe: se responde `ITEM_REVOKED` con `revoked_item_count: 0`, que Mercado lee
    como "nada que quitar". Si el ítem no había llegado, la orden queda anotada en `revoked_orders`.
  - `RESERVED` o `CONSUMED`: el ítem está en uso y no se quita. Se responde `ITEM_REVOKE_FAILED` con `reason` `ITEM_RESERVED` o
    `ITEM_ALREADY_CONSUMED`, y queda una línea de auditoría `ITEM_REVOKED` con `result=REJECTED` para conciliar a mano.
- **Orden ya cobrada:** un ítem `EQUIPPED` siempre tiene el hold `COMMITTED`, o sea, ya pagado. Mercado no debería pedir revocar una orden
  así: su rollback (`PurchaseRollbackServiceImpl`) solo corre con la orden en `ITEM_PROVISION_REQUESTED` o `ITEM_PROVISIONED`, y lo dispara un
  hold vencido o liberado (la conciliación revoca solo con el hold `PENDING` o `RELEASED`; con `COMMITTED` confirma). Es lo que se leyó en su
  `develop`, no un acuerdo escrito. Accounting no mira el hold al revocar: si llegara el pedido, el ítem se quita igual.
- **Confirmado por Mercado por escrito (tpi-market#209, 2026-10-21):**
  - **`ITEM_REVOKE_FAILED`:** es lo que quieren cuando el ítem ya se usó. Marcan la orden con `revoke_failed = true` y `review_reason = ITEM_REVOKE_FAILED`,
    emiten la métrica `market.purchase.revoke_failed{reason}` y dejan un log `ERROR` para la revisión manual desde backoffice.
  - **`order_id` de `ITEM_CONFIRMED`:** en los ambientes desplegados es siempre el UUID `order_ref` de la orden (`order.bankOrderId()`), el mismo que viaja en el hold.
    Accounting lo exige desde HU110 T06: un `order_id` que no sea un UUID canónico va al DLT, sin acreditar.
- La respuesta lleva `correlation_id` igual al del pedido (o al `event_id`, si no vino), sale por `accounting.events` con key
  `student_id:course_id` y es idempotente por `event_id`: un repetido reenvía la misma respuesta.
- **Orden revocada antes que el ítem:** si después llega el `ITEM_CONFIRMED` de esa orden, no se acredita y se responde `ITEM_CREDIT_FAILED`
  con `reason` `ORDER_REVOKED`. La marca se lee dentro de la acreditación, con la cuenta ya bloqueada y una lectura `FOR SHARE` (como
  `challenge_settlements`), así que una revocación no puede confirmarse entre la lectura y el alta del ítem: no hay carrera.
- **Detalles:** `revoke_reason` se guarda en `revoked_orders` truncado a 64 caracteres (la auditoría lo lleva entero). Si la cuenta no
  existe se responde `ITEM_REVOKED` con cero **sin anotar la orden**: no hay fila a la que colgarla, y si la cuenta aparece después, un
  `ITEM_CONFIRMED` de esa orden se acredita.
- Un ítem `REVOKED` no aparece en `GET .../me/items` ni en `equip-summary`, y sí en el historial (`items-history`) con su estado.
- Auditoría: línea `ITEM_REVOKED` (actor `SERVICE` = el `producer` de Mercado) con `revokeReason`, `revokedItems` y, si hubo ítem, su id.
  Se cuenta en `accounting_inventory_revocation_total` (ver la sección 10).

## 5. Reglas transaccionales y orden de bloqueos

- Toda escritura toma primero el bloqueo de la cuenta, después el del hold (si hay) y por último el de los ítems (`lockById` refresca cada ítem
  desde la base, así que cada paso de una fixture o un test va en su propia transacción).
- Los eventos de salida se escriben en el outbox dentro de la misma transacción que el cambio de estado.
- `ITEM_CREDITED` deriva su `eventId` del `ITEM_CONFIRMED` recibido, y `ITEM_CONSUMED` del par ítem + intento: un reintento conserva su identidad.

## 6. Contratos

| Evento | Sentido | Tópico | Clave |
|---|---|---|---|
| `ITEM_CONFIRMED` | Consume (Mercado) | `market.events` | `studentId` |
| `ITEM_EQUIP_REQUESTED` / `ITEM_UNEQUIP_REQUESTED` | Consume (sin publicador hoy) | `accounting.events` | — |
| `ITEM_CREDITED`, `ITEM_CONSUMED` | Publica | `accounting.events` | `studentId:courseId` |
| `ITEM_EQUIP_RESULT` / `ITEM_UNEQUIP_RESULT` | Publica (respuesta) | `accounting.events` | `studentId:courseId` |

El detalle de los payloads está en `docs/contracts/accounting-service.asyncapi.yaml`. Reserva y liquidación son del flujo de desafíos y
están en `docs/accounting-modelo.md`, sección 4.b.

## 7. Consultas y matriz de permisos

La autorización es en dos capas: el rol en `@PreAuthorize` y la regla de negocio en el caso de uso. Nada de la cuenta se lee antes de autorizar.
El Gateway manda `ALUMNO` y `PROFESOR`; `GatewayIdentityFilter` los normaliza a `ROLE_STUDENT` y `ROLE_PROFESSOR`, por eso la tabla dice `STUDENT`.

| Endpoint | Roles | Notas |
|---|---|---|
| `GET .../accounts/me/items` | `STUDENT` | El alumno sale de `X-User-Id`, nunca de un parámetro |
| `GET .../accounts/{studentId}/items` | `ADMIN` | Un `STUDENT` recibe 403 aunque pida su propio id |
| `GET .../accounts/{studentId}/items-history` | `ADMIN` | Paginado. Un `STUDENT` recibe 403 |
| `GET .../accounts/{studentId}/equip-summary` | `MS`, `ADMIN`, `STUDENT` solo su cuenta | `PROFESOR` recibe 403. Un servicio exige además `accounting.account.read` (PR #350, ver la sección 9) |
| `PUT .../accounts/me/items/equipped` | `STUDENT` | El alumno sale de `X-User-Id`. `ADMIN`, `PROFESOR`, `GESTOR` y un servicio reciben 403: nadie equipa por otro |

`/me/items` y la ruta de ADMIN devuelven, por ítem: `item_instance_id`, `item_name`, `item_type`, `status`, `created_datetime`,
`max_charges` y `remaining_uses`. Desde el PR #173 (mergeada) llevan también `catalog_item_id`, `item_effect` y `applicable_challenge_scope`. `equip-summary` viaja
en snake_case desde el 2026-10-11.

**Auditoría y alarmas**
- `ITEMS_HISTORY_QUERY` e `ITEMS_QUERY` (ambas de ADMIN) ya dejan línea en `accounting.audit` (PR #169, mergeada). `/me/items` no deja.
- `ITEM_CREDITED` deja una línea por cada `ITEM_CONFIRMED` acreditado (PR #181, mergeada): actor `SERVICE` (el `producer` del evento) y los
  detalles `eventId`, `itemInstanceId` y `catalogItemId`.
- `ITEMS_EQUIPMENT_UPDATED`, del `PUT .../items/equipped`, con los conteos de la selección (`selected`, `equipped`, `unequipped`,
  `rejected`) y nunca la lista de ids. Se escribe con `record` después del commit.
- Un ítem reservado que ya no tiene cargas, esté o no listado por Motor, deja un log `CRITICAL` (PR #171, mergeada). Si además
  se gasta, el intento termina en el DLT. La línea sale una vez por intento de entrega, hasta 3 veces por liquidación rota.

## 8. Respuestas a las preguntas abiertas (OQ-1 y OQ-2)

**OQ-1: ¿de dónde sale `maxCharges`?**
- *Opción elegida:* (a), Mercado manda `maxCharges` en `ITEM_CONFIRMED`.
- *Quién lo confirmó:* Mercado, en su respuesta del 2026-10-06. Pidió además que Accounting acepte cualquier `catalogItemId`.
- *Implementado:* PR #159 (mergeada el 2026-10-08). Se eliminó el catálogo local `InventoryCatalog` y la excepción `CatalogItemNotFoundException`.
- *Queda pendiente de Mercado:* que mande `maxCharges` en cada ítem por cargas. Sin él, y sin `duration_minutes`, el `ITEM_CONFIRMED` va al DLT. Los ítems por tiempo
  (`max_charges: null` con `duration_minutes`) no tienen soporte: se responde `ITEM_CREDIT_FAILED` con `UNSUPPORTED_ITEM_MODE`.

**OQ-2: ¿qué dispara desequipar?**
- *Opción implementada:* (a), un evento `ITEM_UNEQUIP_REQUESTED` con la misma forma que el de equipar.
- *Confirmación:* **Roadmap queda fuera del flujo de equipar.** Lo escrito es su decisión del 30/09 (tpi-roadmap#112, mergeada el 2026-10-05) y su `develop`, que no tiene productor de `ITEM_EQUIP_REQUESTED` y expone el inventario de solo lectura. Que este endpoint reemplace al §5 de su acta lo acordamos por chat el 2026-10-10 y falta la constancia de su lado. El flujo de Kafka existe y está probado de punta a punta contra la base
  (`ItemUnequipDispatchMySqlIntegrationTest`), y queda como camino alternativo, sin publicador.
- *Siguiente paso:* **hecho (2026-10-10).** `PUT .../accounts/me/items/equipped`, rol `STUDENT`, con su propio método (`replaceEquippedSelection`), no el caso de uso del comando. El cuerpo es la selección completa, así que una llamada equipa y desequipa: resuelve OQ-2 sin un evento propio para desequipar. Detalle en `accounting-modelo.md`, 4.b.b.a.

## 9. Pendientes e integraciones abiertas

| Qué | Responsable | Estado |
|---|---|---|
| Endpoint HTTP de equipar y desequipar | Juli | **Hecho (2026-10-10).** `PUT .../accounts/me/items/equipped`: el cuerpo es la selección completa (equipa y desequipa en una llamada), rol `STUDENT`, snake_case, sin evento. Forma elegida con Aylen; falta probarlo en la mesh y que el front la consuma |
| Un ítem por efecto | Juli, con Flor, Motor y Mercado | **Hecho en la reserva y en el equipamiento por fila:** `ChallengeItemSelector` reserva a lo sumo un ítem por efecto, el más viejo (Flor, commit `0e79f47b`, 2026-10-19). Desde el 2026-11-03, `equipItems` y el PUT rechazan otra instancia del mismo efecto en la misma fila con `DUPLICATE_EFFECT_IN_ROW`; en filas distintas se admite. El acuerdo original de la reserva se comunicó a Motor en tpi-engine-challenge#331. |
| Filtro de ítems en la reserva (HU-43 de Motor) | Flor, con Motor | **Implementado en Accounting** (PR #199, mergeada): la reserva acepta un `item_filter` opcional con `items_allowed`, `allowed_effects` y `max_items`. Motor ya lo manda en su código; falta su despliegue y una prueba cruzada. En un examen no se reservan los ítems con `usable_in_exams=false` |
| Ítem sobre una cuenta inactiva o que no se puede acreditar | Juli y Mercado | **Implementado en el PR #246:** se responde `ITEM_CREDIT_FAILED` (ver 4.1). Mercado ya lo consume en su `develop`. Falta avisar a Tema 11 para `contratos-kafka` |
| Multiplicador configurable e ítems por tiempo | Fase 3 | Issue `#431` y HU88 (`consumptionRule` quedó en la #148) |
| Exigir el scope de servicio en `equip-summary` | Bruno | `GET /holds/{holdId}` ya lo exige (PR #205) y Mercado ya lo configuró (tpi-market#139; su issue #126 está cerrada). Hecho en el PR #350; no se mergea hasta que Roadmap y Mercado confirmen que sus instancias en la mesh mandan el scope (tpi-roadmap#139 ya respondida) |
| `ids no reservados` como línea de auditoría | Juli y Flor | HU63 T08 |

## 10. Métricas

> **Estado:** las métricas de acreditación, cargas y equipar se implementaron en el PR #183 (mergeada el 2026-10-10); la de revocaciones, en el PR #338. El catálogo de `metrics.md` enlaza esta sección.

Se publican en `/actuator/prometheus` (puerto de management, `8091`). Las escribe `InventoryMetrics`, que es el único lugar que conoce los
nombres. La convención (nombres, tags, cuándo se cuenta) está en `docs/observability/metrics.md`; acá va qué mide cada una.

Las cuatro se cuentan **después del commit**: un mensaje que se revierte y se reintenta no suma dos veces. Las series nacen en 0 al arrancar, así
que `increase()` ve el primer hecho. Ninguna lleva un id en los tags.

| Métrica en Prometheus | Tags y valores | Qué cuenta | Dónde se cuenta |
|---|---|---|---|
| `accounting_inventory_credit_total` | `result`: `credited`, `duplicate` o `rejected` | Cómo terminó una acreditación. `credited`: se creó el ítem. `duplicate`: la orden ya tenía su instancia (otro `eventId`) y se respondió con el mismo `ITEM_CREDITED`. `rejected`: la acreditación se rechazó, porque la orden ya tenía otro ítem de catálogo (`ORDER_ITEM_MISMATCH`) o por alguno de los motivos de `ITEM_CREDIT_FAILED`. Cuenta lo mismo que la línea de auditoría `ITEM_CREDITED` | `InventoryItemServiceImpl.creditItem`, dentro de la transacción del mensaje |
| `accounting_inventory_consumption_total` | `result`: `consumed` o `available` | Una carga gastada por un intento liquidado. `consumed`: era la última y el ítem es terminal. `available`: quedan cargas y vuelve a su fila, `EQUIPPED` (un escudo de 2 cargas; el nombre del tag es anterior a ese cambio) | `InventoryItemServiceImpl.resolveReservedItemsForChallenge`, una por cada ítem que Motor listó y que estaba reservado |
| `accounting_inventory_equipment_total` | `action`: `equip` o `unequip`; `result`: `changed` o `rejected` | Los **ítems** de un pedido de equipar o desequipar (no los pedidos): los que cambiaron de estado y los que se informaron como rechazados | `InventoryItemTransactionServiceImpl`, los dos caminos: `transition()` (Kafka) y `replaceEquippedSelection` (HTTP) |
| `accounting_inventory_revocation_total` | `result`: `revoked`, `nothing`, `reserved` o `consumed` | Cómo terminó un pedido de revocación de Mercado (`ITEM_REVOKE_REQUESTED`). `revoked`: el ítem estaba `AVAILABLE` o `EQUIPPED` y se quitó. `nothing`: no había nada que quitar (ya estaba `REVOKED`, la orden todavía no tenía ítem y quedó anotada, o la cuenta no existe) y se respondió `ITEM_REVOKED` con 0. `reserved` y `consumed`: el ítem está en un desafío o ya se gastó, no se quitó y se respondió `ITEM_REVOKE_FAILED`; son los que piden **conciliar a mano** | `ItemRevocationServiceImpl.revoke`, un conteo por pedido |

**Qué no suma**
- Un `ITEM_REVOKE_REQUESTED` repetido (mismo `event_id`) no suma en `revocation`: se contesta de nuevo con la respuesta guardada, sin volver a correr el servicio (`CommandReplyProcessor`). Uno con otro `event_id` sobre la misma orden sí suma: como `nothing` si el ítem ya estaba `REVOKED`, la orden no tenía ítem o la cuenta no existe, y como `reserved` o `consumed` si el ítem sigue en un desafío o ya se gastó.
- Un ítem que Motor no listó, o un id que no estaba reservado, no gasta ninguna carga: no aparece en `consumption`.
- Un `ITEM_CONFIRMED` repetido con el mismo `eventId` no suma en `credit`: se descarta antes de llegar al servicio. Una acreditación que falla por un motivo de negocio (cuenta inexistente o inactiva, ítem no almacenable, ítem por tiempo) tampoco suma en `credited`: se responde `ITEM_CREDIT_FAILED` y suma en `rejected`. Una falla técnica revierte la transacción y el mensaje se reintenta; si sigue fallando, va al DLT.
- **`equipment` cuenta lo que cambió de estado, no el conjunto en que quedó la cuenta.** Un ítem ya equipado y vuelto a listar no suma.
  Los dos caminos cuentan: el de Kafka en `transition()` y el HTTP en `replaceEquippedSelection`. El pedido HTTP suma en las **dos
  acciones** a la vez, porque una sola llamada equipa y desequipa, y los rechazos van siempre bajo `equip`, que es lo que se quiso hacer.
- `rejected` suma los rechazos de una acreditación: los motivos de `ITEM_CREDIT_FAILED` (`ACCOUNT_NOT_FOUND`, `ACCOUNT_INACTIVE`, `INVALID_ITEM`, `UNSUPPORTED_ITEM_MODE`, `ORDER_REVOKED` y, desde #521, `ORDER_ITEM_MISMATCH`), una vez cada uno. No tiene tag `reason`: el motivo queda en la línea de auditoría `ITEM_CREDITED`.

**Panel.** Fila "Inventario" del dashboard "Accounting" (`docs/observability/grafana/accounting-dashboard.json`), con cuatro paneles de la última hora:

| Panel | Consulta |
|---|---|
| Acreditaciones de ítems | `sum by (result) (increase(accounting_inventory_credit_total{job="$job"}[1h]))` |
| Cargas gastadas | `sum by (result) (increase(accounting_inventory_consumption_total{job="$job"}[1h]))` |
| Equipar y desequipar | `sum by (action, result) (increase(accounting_inventory_equipment_total{job="$job"}[1h]))` |
| Revocaciones de ítems | `sum by (result) (increase(accounting_inventory_revocation_total{job="$job"}[1h]))` |

Un panel en 0 no es un error: la serie existe desde el arranque y solo quiere decir que todavía no pasó nada desde entonces.

## 11. Tests

Se corren con `./mvnw verify` (incluye Checkstyle y PMD). Los más útiles para entender el flujo:
- **Estado y reglas:** `InventoryItemServiceImplTest`, `InventoryItemServiceIntegrationTest`.
- **Consultas y permisos:** `InventoryQueryEndToEndTest` (con la seguridad real), `InventoryQueryControllerSecurityTest`.
- **Desafíos de punta a punta, contra MySQL:** `ChallengeFlowEndToEndMySqlIntegrationTest` (compra, equipar, reserva, cierre con y sin escudo, anulación).
- **Baja y reactivación:** `AccountInventoryLifecycleIntegrationTest`, `AccountDeactivationMySqlIntegrationTest`.
- **Desequipar por el despacho común:** `ItemUnequipDispatchMySqlIntegrationTest`.
- **Armar ítems en tests de otros dominios:** `InventoryItemFixtures` (comprar, equipar, reservar, consumir, con cargas y alcance).
