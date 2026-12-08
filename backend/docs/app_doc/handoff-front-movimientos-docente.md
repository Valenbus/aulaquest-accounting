# Handoff al front: pantalla "Movimientos" del docente

Estado al 2026-11-09. El back está en `develop`: la pantalla entró con la #423 y la paginación por transacción con la #476 y la #481 (#456). La paginación por transacción del front es 2026-P4-FE/2026-PIV-TPI-FE#2496, mergeada el 2026-11-09. Este documento queda como referencia del contrato.

## Qué es y qué ya está decidido

- Es una pantalla **de solo lectura** para el equipo docente (PROFESSOR, GESTOR y ADMIN) dentro de **Mercado del curso**: la pestaña **"Análisis" pasa a llamarse "Movimientos"** y su contenido se reemplaza por esta pantalla. **Mercado dio el OK.**
- El profesor ve cada movimiento (cuándo, por qué, de qué desafío fue) y no corrige nada desde acá. No hay botones de acción en ninguna fila.
- Hay una sola pantalla, "Economía", con un selector **Economía / Ranking** arriba a la derecha. El Ranking es el componente de Roadmap, embebido sin cambios.
- **El estilo y el diseño del mock están aprobados.** Las aclaraciones van siempre con el ícono de ayuda (`app-help-hint`), nunca con texto fijo en la pantalla.
- **No se muestra ningún id** (de alumno, intento, orden, asiento ni ítem). Todo en lenguaje natural.

## El mock

`docs/mocks/movimientos-docente.html` (abrirlo en el navegador; es autocontenido). Se puede navegar entre Economía y Ranking, filtrar, buscar, desplegar cada fila ("Ver más"), saltar de una reversión a su movimiento original y abrir cada ícono de ayuda. Los datos son de ejemplo. El botón "◐ Tema" alterna claro y oscuro.

## De dónde sale cada dato

| Parte de la pantalla | Fuente | Notas |
|---|---|---|
| Encabezado del curso y pestañas del curso | Lo que ya existe | Sin cambios |
| Pestañas de Mercado | Lo que ya existe | Renombrar "Análisis" → "Movimientos" |
| Tabla de movimientos | **Nuevo:** `GET /api/accounting/courses/{courseId}/economy/movements` | Ver "El endpoint de movimientos" |
| Nombre y legajo del alumno | Participantes del curso (Cursos) | Cruce por `student_id`. El legajo puede venir vacío: en ese caso, solo el nombre |
| Búsqueda por nombre o legajo | Participantes del curso | El front busca en el padrón y manda los `student_id` que coinciden (repetido, hasta 100) |
| Nombre del desafío | Motor: `GET /api/engine-challenge/courses/{courseId}/students/{studentId}/grade/breakdown` | Ver "Nombre del desafío" |
| Ítem de una compra | Mercado: `GET /api/market/courses/{courseId}/sales/history` | Ver "Ítem de una compra" |
| Cards Monedas, Vidas e Ítems | `GET /api/accounting/courses/{courseId}/economy/summary?from&to` (ya existe; **nuevo:** bloque `items`) | Ver "Cards" |
| Card Catálogo | Lo que hoy muestra la pestaña Análisis de Mercado | Reusar su data-access (`catalog-summary.service` y el resumen de ventas) |
| Ranking | Componente de Roadmap | Tal cual, sin modificar |

## El endpoint de movimientos

`GET /api/accounting/courses/{courseId}/economy/movements?page=0&size=20&from&to&resource&movement_type&student_id`

- **Quién:** ADMIN, PROFESSOR o GESTOR. PROFESSOR y GESTOR tienen que estar asignados a la cohorte en Cursos; si no, 403. Con el flag del back apagado, 404.
- **Orden:** siempre del más nuevo al más viejo. La paginación es del servidor (`size` hasta 100).
- **Filtros** (todos opcionales y repetibles; se suman):
  - `resource`: `COINS`, `LIVES` o `ITEMS`.
  - `movement_type`: cualquier tipo de monedas, de vidas o de ítems (tabla de abajo).
  - `student_id`: hasta 100.
  - `from` / `to`: ISO-8601 con zona; `from` incluido, `to` excluido.
- **Fechas y horas:** Accounting devuelve cada `created_datetime` en UTC (termina en `Z`: `2026-10-08T21:47:00Z`). La pantalla siempre las muestra en **hora de Argentina** (`America/Argentina/Buenos_Aires`, UTC−3, sin horario de verano) y en **formato de 24 horas**, nunca con a. m. / p. m.: `08/10/2026 18:47`. El período del filtro también se arma en hora de Argentina: "desde el 01/10" se manda como `from=2026-10-01T00:00:00-03:00`.
- **Errores:** un valor desconocido, una página mayor a 100 o una ventana invertida dan 400 con `code` de validación y el parámetro en `errors[].field`. El cuerpo es el `ErrorApi` común.
- **Por transacción (`group=transaction`, #456):** cada fila trae `transaction_ref`, con el mismo texto que calcula `transactionRef` en `movement-transactions.ts` (`order:<orden>`, `attempt:<intento>`, `undo:<orden o intento>`), salvo una rectificación, que suma su revisión (`fix:<intento>:<revisión>`) y ya no necesita la regla de los 5 minutos; `null` en un movimiento que no se une con nada. La transacción es `student_id` + `transaction_ref`. Con `group=transaction` la página trae transacciones enteras: `size`, `total_elements` y `total_pages` cuentan transacciones, todas las páginas menos la última traen `size`, y las partes de cada una vienen juntas. La transacción se fecha por su primera parte (eso decide el período y el orden) y entra si alguna de sus partes cumple los filtros. Con eso el front puede dejar de leer el período entero y paginar en el servidor. El premio del minijuego del cofre (`CHEST_REWARD_CREDIT`) va solo, sin `transaction_ref`, y se muestra como "Recompensa del cofre en el mapa".

Cada fila trae `resource`, `student_id` y **la misma entrada que ya devuelve el historial del alumno**: `coins`, `lives` o `item` (una sola, la del `resource`). Así se puede reusar el mapeo de la vista del alumno (`toWalletMovements` y los DTO `BackendCoinsMovement`, `BackendLivesMovement`, `ItemLedgerEntry`). `requested_by_role` viene en una reversión y en un movimiento a mano; `requested_by` (el UUID de la persona), solo en un movimiento a mano.

```json
{
  "content": [
    {
      "resource": "COINS",
      "student_id": "8b1d…",
      "coins": {
        "id": "…", "amount": -150.00, "balance_after": 1180.00,
        "movement_type": "COINS_REVERSAL", "source_reference_id": "…",
        "description": "Entrega duplicada de otro alumno",
        "created_datetime": "2026-10-08T21:47:00Z",
        "reversion_of_id": "…", "reversed_by_entry_id": null
      },
      "lives": null, "item": null,
      "requested_by": null,
      "requested_by_role": "PROFESSOR",
      "transaction_ref": "undo:…"
    },
    {
      "resource": "ITEMS",
      "student_id": "3f0a…",
      "coins": null, "lives": null,
      "item": {
        "id": "…", "item_instance_id": "…", "item_name": "Escudo", "item_type": "SHIELD",
        "movement_type": "RESOLVED", "remaining_uses_after": 0, "max_charges": 2,
        "challenge_id": "…", "order_id": "…", "created_datetime": "2026-10-12T13:15:00Z"
      },
      "requested_by": null,
      "requested_by_role": null,
      "transaction_ref": "attempt:…"
    }
  ],
  "page": 0, "size": 20, "total_elements": 41, "total_pages": 3
}
```

### Filtro "Tipo" del mock → parámetros

| Opción | Parámetros |
|---|---|
| Todos los tipos | ninguno |
| Monedas (todas) | `resource=COINS` |
| Compras de Mercado | `movement_type=DIRECT_PURCHASE_DEBIT&movement_type=AUCTION_WIN_DEBIT&movement_type=AUCTION_LOSING_BID_DEBIT&movement_type=COLLECTIVE_PURCHASE_DEBIT&movement_type=COLLECTIVE_FORFEIT_DEBIT` |
| Desafíos | `movement_type=CHALLENGE_CREDIT&movement_type=CHALLENGE_ADJUSTMENT_CREDIT&movement_type=CHALLENGE_ADJUSTMENT_DEBIT` |
| Compra directa | `movement_type=DIRECT_PURCHASE_DEBIT` |
| Subasta | `movement_type=AUCTION_WIN_DEBIT&movement_type=AUCTION_LOSING_BID_DEBIT` |
| Meta colectiva | `movement_type=COLLECTIVE_PURCHASE_DEBIT&movement_type=COLLECTIVE_FORFEIT_DEBIT` |
| Casino (heredado) | `movement_type=CASINO_BUY_IN_DEBIT&movement_type=CASINO_PAYOUT_CREDIT` (#503; el casino se retiró y ya no se escriben asientos nuevos: solo historial; no entra en "Compras de Mercado") |
| Vidas | `resource=LIVES` |
| Ítems | `resource=ITEMS` |
| Reversiones | `movement_type=COINS_REVERSAL&movement_type=LIFE_REVERSAL` |
| Ajustes manuales | `movement_type=MANUAL_GRANT_CREDIT&movement_type=MANUAL_GRANT_DEBIT` |

Los enlaces de las cards ("Ver movimientos de monedas →", etc.) ponen el filtro correspondiente.

### Tipo de movimiento → etiqueta y título

La vista del alumno ya tiene traducciones para la mayoría (`accounting.movements.*`): reusarlas. Los textos van por i18n, en `es` y `en`.

| `resource` | `movement_type` | Etiqueta | Título |
|---|---|---|---|
| COINS | `CHALLENGE_CREDIT` | Desafío | Desafío aprobado |
| COINS | `CHALLENGE_ADJUSTMENT_CREDIT` / `_DEBIT` | Ajuste | Ajuste por cambio de nota |
| COINS | `DIRECT_PURCHASE_DEBIT` | Compra | El ítem comprado ("Escudo ×2"), o "Compra en Mercado" si Mercado no responde |
| COINS | `AUCTION_WIN_DEBIT` | Subasta | Subasta ganada |
| COINS | `AUCTION_LOSING_BID_DEBIT` | Subasta | Oferta perdedora cobrada (subasta en la que pagan las ofertas perdedoras) |
| COINS | `COLLECTIVE_PURCHASE_DEBIT` | Meta | Aporte a una meta cumplida |
| COINS | `COLLECTIVE_FORFEIT_DEBIT` | Meta | Monedas perdidas en una meta no cumplida |
| COINS | `CHEST_REWARD_CREDIT` | Cofre | Recompensa del cofre en el mapa (el minijuego, PR #420). Va sola: `transaction_ref` en `null` |
| COINS | `CHEST_COIN_PRIZE_CREDIT` | Cofre | Monedas que dio un cofre comprado en la tienda (#419). Fase `order`, origen `chest`: se une con el `DIRECT_PURCHASE_DEBIT` del cofre en la misma transacción |
| COINS | `CASINO_BUY_IN_DEBIT` | Casino | Heredado: el casino se retiró (solo asientos históricos). Entrada a una sala del casino (#503). Fase `order`: `source_reference_id` es el `order_id` del hold `CASINO_BUY_IN` |
| COINS | `CASINO_PAYOUT_CREDIT` | Casino | Heredado: el casino se retiró (solo asientos históricos). Retiro de una sesión del casino, las fichas que quedaron (#503). Fase `order`: `source_reference_id` es el `session_id` de Mercado, no el `order_id` de la entrada, así que no se une con ella en la misma transacción. |
| COINS | `MANUAL_GRANT_CREDIT` | Premio | Monedas acreditadas a mano por un profesor o un admin; el motivo está en `coins.description` |
| COINS | `MANUAL_GRANT_DEBIT` | Descuento | Monedas quitadas a mano; el motivo está en `coins.description` |
| COINS | `COINS_REVERSAL` | Reversión | Reversión de un desafío |
| LIVES | `CHALLENGE_DEDUCT` | Vida | Vida perdida en un desafío |
| LIVES | `CHALLENGE_RECOVERY_CREDIT` | Vida | Vida recuperada |
| LIVES | `LIFE_PURCHASE_CREDIT` | Vida | Vida comprada |
| LIVES | `INITIAL_CREDIT` | Vida | Vidas iniciales |
| LIVES | `CHALLENGE_LOSS_ADJUSTMENT_*`, `CHALLENGE_RECOVERY_ADJUSTMENT_*` | Ajuste | Ajuste de vida por cambio de nota |
| LIVES | `LIFE_REVERSAL` | Reversión | Reversión de un desafío |
| ITEMS | `ACQUIRED` | Ítem | "{ítem} recibido" |
| ITEMS | `RESOLVED` | Ítem | "{ítem} usado en un desafío" |
| ITEMS | `CHARGE_RESTORED` | Ítem | "Carga devuelta: {ítem}" |
| ITEMS | `RECTIFICATION_SPENT` / `RECTIFICATION_RESTORED` | Ajuste | "Carga de {ítem} gastada / devuelta por cambio de nota" |
| ITEMS | `REVOKED` | Ítem | "{ítem} revocado" |

Colores de los chips como en el mock: monedas en ámbar, vidas en rojo, ítems en violeta, compras en azul, ajustes en dorado, reversiones en gris.

## Detalle de cada fila

Patrón: **el mismo de `wallet-movements`** (botón "Ver más" con chevron a la derecha, el detalle se despliega en la misma fila y se colapsa; `aria-expanded` y `aria-controls`). Se muestra solo lo que hay, en lenguaje natural:

| Campo | Cuándo | De dónde |
|---|---|---|
| Monto | Monedas y vidas | `coins.amount` / `lives.quantity` |
| Saldo después / Vidas después | Monedas / vidas | `coins.balance_after` / `lives.lives_after` |
| Fecha | Siempre | `created_datetime` |
| Estado: Vigente / Revertido | Monedas y vidas | Revertido si `reversed_by_entry_id` no es nulo |
| Resultado (Aprobado / Desaprobado) | Movimientos de desafío | Sale del `movement_type`, no de otro servicio |
| Desafío | Si Motor lo conoce | Ver "Nombre del desafío" |
| Ítem comprado | Compra directa | Ver "Ítem de una compra" |
| Ítem y cargas ("0 de 2") | Movimientos de ítems | `item.item_name`, `item.remaining_uses_after` / `item.max_charges` |
| Motivo | Reversiones y movimientos a mano | `description` |
| Pedida por | Reversiones y movimientos a mano | `requested_by_role`: `PROFESSOR` → "Profesor", `ADMIN` → "Administrador", `SERVICE` → la pidió un servicio, sin una persona detrás (hoy solo la devolución de una compra de Créditos de IA que no se entregó, tpi-accounting#435; el texto lo define el front). En un movimiento a mano, `requested_by` trae además el UUID de la persona (en una reversión viene en `null`, también con `SERVICE`) |
| "Ver la reversión →" / "Ver el movimiento original →" | Reversiones y revertidos | `reversed_by_entry_id` / `reversion_of_id`: abre la otra fila si está en la lista cargada |

- `description` **solo se muestra en una reversión o en un movimiento a mano** (`MANUAL_GRANT_CREDIT`, `MANUAL_GRANT_DEBIT`): en el resto lleva ids internos (la misma regla de la vista del alumno).
- Si la otra punta de una reversión no está en la página cargada, se muestra el texto sin el enlace.

### Nombre del desafío

Motor no tiene una consulta "intento → desafío" para el docente, pero el desglose de nota de un alumno sí la trae y el docente puede pedirlo (Motor valida la asignación):

`GET /api/engine-challenge/courses/{courseId}/students/{studentId}/grade/breakdown` → `challenges[].title` y `challenges[].attempts[].attempt_id`.

- Clave del intento: `coins.source_reference_id` o `lives.source_reference_id` en un movimiento de desafío, e `item.challenge_id` en uno de ítems.
- Pedirlo recién al desplegar la fila y guardarlo por alumno (una llamada por alumno, no por fila). El front ya tiene el modelo de esa respuesta (`cohort-grades.models.ts`).
- Si el intento no aparece (por ejemplo, un intento de recuperación de vidas), se omite el campo "Desafío". Nunca se muestra el id.

### Ítem de una compra

`GET /api/market/courses/{courseId}/sales/history?student_id={id}&from={día}&to={día}` → buscar la fila con `order_ref` igual a `coins.source_reference_id` y usar `item_name` y `units`. El docente puede pedirlo (Mercado valida que dicte el curso).

- Solo cubre compras directas y de cofres. Una subasta o una meta no traen el ítem: no se muestra.
- Si Mercado no responde, el título queda "Compra en Mercado" y el detalle sin ítem, sin toast de error (como hoy la vista del alumno).

## Cards

De `GET /api/accounting/courses/{courseId}/economy/summary?from&to` (con el período elegido arriba):

| Card | Filas | Campos |
|---|---|---|
| Monedas | En circulación, Ganadas, Gastadas, Reservadas, Promedio por alumno | `coins.in_circulation`, `coins.earned`, `coins.spent`, `coins.reserved`, `coins.average_per_student` |
| Vidas | Perdidas, Promedio por alumno, Alumnos sin vidas | `lives.lost_total`, `lives.average_per_student`, `lives.students_without_lives` |
| Ítems (**nuevo**) | Disponibles, Equipados, En uso en un desafío, Consumidos, Revocados | `items.available`, `items.equipped`, `items.reserved`, `items.consumed`, `items.revoked` |
| Catálogo | Ofertas, Activas, Unidades vendidas, Monedas gastadas | Mercado, lo que hoy muestra su pestaña Análisis |

- `items` es **el estado de hoy** de los ítems de los alumnos activos: no depende del período. Eso se aclara con el ícono de ayuda.
- Un promedio `null` (cohorte sin cuentas activas) se muestra como "—", nunca como 0.

## Íconos de ayuda (`app-help-hint`)

Siguiendo el skill `help-hint` del front: de 1 a 3 pasos, una oración cada uno.

| Dónde | Título | Pasos propuestos |
|---|---|---|
| Monedas › Gastadas | Gastadas | Son las monedas que los alumnos gastaron en el período elegido. · Suman las compras en la tienda, las subastas ganadas y lo aportado a metas colectivas. · Si una compra se revierte, se descuenta de este total. |
| Monedas › Reservadas | Reservadas | Son monedas apartadas para una compra o una puja que todavía no se confirmó. · No cuentan como gastadas: si la compra no se concreta, vuelven al alumno. |
| Vidas › Perdidas | Vidas perdidas | Son las vidas que los alumnos perdieron en el período elegido. · Si se anula un intento o la nota se corrige a aprobado, esa pérdida se descuenta. |
| Card Ítems (título) | Ítems | Son los ítems que tienen hoy los alumnos activos, según su estado. · No dependen del período elegido: muestran cómo están ahora. |
| Card Catálogo (título) | Catálogo | Son las ofertas de la tienda del curso y lo que se vendió. · Cuenta desde que se abrió la tienda, sin importar el período elegido. |
| Catálogo › Monedas gastadas | Monedas gastadas en la tienda | Son las monedas que se gastaron en la tienda del curso. · No incluye subastas ni metas colectivas, por eso puede ser menor que Gastadas. |

Los textos en castellano de la tabla **los aprobó Aylen el 2026-11-01** (los de Catálogo los tiene que aprobar Mercado igual, porque es su concepto).

## Internacionalización (i18n)

Revisado contra el `develop` del front el 2026-11-01:

- **Tres idiomas, no dos.** `src/assets/i18n/es.json`, `en.json` y `pt.json`. `core/i18n/dictionaries.spec.ts` falla si una clave falta en alguno de los tres (el skill `help-hint` dice "es y en", pero el test exige también `pt`).
- **Ningún texto escrito a mano** en un `.ts` o un `.html`: todo pasa por el pipe `t` o por `I18nPort`. Lo controla `npm run check:i18n` (gate de literales en castellano, con baseline: un archivo nuevo arranca en cero).
- **Reusar lo que ya existe** en `accounting.movements`: `kinds.coins.*` y `kinds.lives.*` (nombre de cada tipo), `withChallenge.*` (tipo + nombre del desafío), `detail.*` (Fecha y hora, Monto, Estado, Revertido, Ítem adquirido, Usos restantes), `more` (el botón de desplegar: en la app dice **"Más info"**, que es el texto que manda aunque el mock diga "Ver más"), `units.*` y `kinds.otherCoins` / `kinds.otherLives` como respaldo para un tipo que todavía no tiene texto (por ejemplo `CHEST_REWARD_CREDIT`, hasta que se le agregue el suyo). Lo que no exista (por ejemplo "Pedida por", "Motivo", "Ver la reversión", las etiquetas de los chips o las opciones del filtro) se agrega en los tres idiomas, en el mismo bloque.
- **Las ayudas no pueden usar los ids que ya existen**: `accounting.help` ya tiene `coins`, `lives`, `movements`, `items`, etc. (las de la vista del alumno, con otro texto). Las del docente van en un bloque propio, por ejemplo `accounting.staffEconomy.help.{spent,reserved,lost,items}`, con su propio mapa de temas al estilo de `help-topics.ts` (por ejemplo `STAFF_ECONOMY_HELP_TOPICS`).
- **Cada tema necesita su evidencia** en un `help-sources.ts` (el tipo no compila sin una entrada por tema). Fuente sugerida: `defined by Aylen Garcia Maestri (Group 12, Accounting), 2026-11-01` y `tpi-accounting@<commit>:docs/accounting-modelo.md` ("Resumen económico por cohorte" y "Movimientos de una cohorte").
- **Catálogo** es de Mercado: sus dos ayudas van en el namespace de Mercado (`marketplace.*`), con la aprobación de Mercado. El skill lo pide así: una feature solo define los conceptos que le pertenecen.
- **Números y fechas** con el formato del idioma elegido, como la vista del alumno (su spec `accounting-i18n.spec.ts` comprueba que en inglés cambian el texto y los números).

### Traducciones propuestas de las ayudas (a confirmar)

El castellano está aprobado; inglés y portugués son traducciones propuestas y las confirma Aylen antes de mergear (regla del skill: la persona aprueba cada texto, en cada idioma).

| Tema | en | pt |
|---|---|---|
| spent | **Spent** · These are the coins students spent in the selected period. · They add up store purchases, won auctions and what was put into group goals. · If a purchase is reversed, it is taken off this total. | **Gastas** · São as moedas que os alunos gastaram no período escolhido. · Somam as compras na loja, os leilões vencidos e o que foi aportado em metas coletivas. · Se uma compra for revertida, ela é descontada deste total. |
| reserved | **Reserved** · These are coins set aside for a purchase or a bid that is not confirmed yet. · They do not count as spent: if the purchase does not go through, they go back to the student. | **Reservadas** · São moedas separadas para uma compra ou um lance que ainda não foi confirmado. · Não contam como gastas: se a compra não se concretizar, voltam para o aluno. |
| lost | **Lives lost** · These are the lives students lost in the selected period. · If an attempt is annulled or the grade is corrected to passed, that loss is taken off. | **Vidas perdidas** · São as vidas que os alunos perderam no período escolhido. · Se uma tentativa for anulada ou a nota for corrigida para aprovado, essa perda é descontada. |
| items | **Items** · These are the items active students have today, by their state. · They do not depend on the selected period: they show how things are now. | **Itens** · São os itens que os alunos ativos têm hoje, de acordo com o seu estado. · Não dependem do período escolhido: mostram como estão agora. |
| catalog (Mercado) | **Catalog** · These are the offers of the course store and what was sold. · It counts since the store opened, whatever period is selected. | **Catálogo** · São as ofertas da loja do curso e o que foi vendido. · Conta desde que a loja abriu, independentemente do período escolhido. |
| catalogSpent (Mercado) | **Coins spent in the store** · These are the coins spent in the course store. · It does not include auctions or group goals, so it can be lower than Spent. | **Moedas gastas na loja** · São as moedas gastas na loja do curso. · Não inclui leilões nem metas coletivas, por isso pode ser menor que Gastas. |

Las dos "Monedas gastadas" pueden dar números distintos y está bien: la de Monedas cuenta todos los gastos del período (tienda, subastas y metas, menos lo revertido) y la de Catálogo solo las ventas de la tienda desde que abrió.

## Pendientes y límites conocidos

- **Despliegue:** `group=transaction` y `transaction_ref` existen en un despliegue con la #481. Sin ella, cada movimiento llega como su propia fila.
- **Premio en monedas del cofre de la tienda:** `CHEST_COIN_PRIZE_CREDIT` (#419) ya está en `develop`. La tabla de fases del front lo tiene que poner en `order`, con origen `chest`; en la #2496 queda como `TODO(tpi-accounting#419)`.
- **Casino (#503), heredado:** el casino de Mercado se retiró y Accounting ya no escribe `CASINO_BUY_IN_DEBIT` ni `CASINO_PAYOUT_CREDIT`, pero los asientos ya escritos siguen en el historial (los ledgers son inmutables). La tabla de fases del front los tiene que poner en `order` y mostrarlos con la etiqueta "Casino", separados de compras y cofres.
- **Búsqueda por legajo:** espera a tpi-course#321 (el legajo vacío en algunas matrículas). Accounting no cambia nada.
- **Textos de ayuda:** castellano aprobado; falta confirmar inglés y portugués (Aylen) y los dos de Catálogo (Mercado).
- **Reversión en otra página:** el enlace entre una reversión y su original solo funciona si las dos filas están cargadas.
- **Nombre del desafío:** depende de que el intento aparezca en el desglose de nota de Motor; si no, la fila queda sin nombre de desafío.
