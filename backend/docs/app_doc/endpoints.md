# Endpoints de Accounting

Todos los endpoints HTTP que expone el servicio hoy, sacados de los controllers. Este documento lista
lo que existe en el código. Los contratos con sus cuerpos de ejemplo y las propuestas que todavía no
se implementaron siguen en [el modelo](../accounting-modelo.md). El contrato OpenAPI de estas
rutas, con sus esquemas, está en [`docs/api_doc/swagger.json`](../api_doc/swagger.json).

## Antes de leer las tablas

- **Prefijo:** todas las rutas cuelgan de `app.api.private-path=/api/accounting`. La única
  excepción es `GET /api/accounting/public/ping`.
- **Entrada:** siempre por el API Gateway. El Gateway autentica y manda la identidad en headers
  (`X-User-Id`, `X-User-Roles`, `X-Service-Scopes`, `X-Organization-Id`). La autorización es de Accounting, en dos capas
  (ver [seguridad de cuentas](../account-security.md)).
- **Rol:** lo que exige el `@PreAuthorize`. `MS` es "lo llama otro servicio". Cuando además pide un
  scope, aparece en la columna, y llega en `X-Service-Scopes` desde el registro de
  `tpi-system-compose`.
- **Permiso:** entre paréntesis, junto al rol, el permiso de persona que declara la ruta
  (`@RequirePermission`, del catálogo de `tpi-system-compose`). Con `authz.mode=off`, el valor por
  defecto, decide el rol; con `on` decidiría el permiso que calcula Users (P1 ya no lo
  bloquea; antes de prenderlo, ver B3 de las notas de adopción).
  La lista completa y qué cubre cada uno: [permisos de persona](../account-security.md#permisos-de-persona).
- **Organización:** sale solo del header `X-Organization-Id`, que escribe el Gateway desde el
  token. Una persona sin organización recibe el 404 de una ruta inexistente; un servicio sin ella,
  403 `ORGANIZATION_REQUIRED` (`code` `FORBIDDEN`, con `type` propio). Una cuenta de otra organización se lee igual que una inexistente.
  Detalle en [organización](../account-security.md#organización).
- **Flag:** el endpoint solo existe con ese flag en `true`. Apagado, responde 404. El valor de cada
  flag por entorno está en el [catálogo de flags](feature-flags.md).
- **`/me`:** el alumno sale siempre de `X-User-Id`, nunca de un parámetro. Un alumno solo ve su
  propia cuenta.
- **Matriz:** cada fila de este documento tiene su fila en `EndpointPermissionMatrixTest`. Un
  endpoint nuevo sin esa fila, o sin `@PreAuthorize`, hace fallar el build.

## Cuentas

| Método | Ruta | Rol | Scope | Flag | Qué devuelve |
|---|---|---|---|---|---|
| GET | `/courses/{courseId}/accounts/me` | STUDENT (`accounting.account-self.read`) | — | `app.accounts.queries-enabled` | Estado de la cuenta activa del alumno: monedas, vidas, reservas. Cuenta inactiva con pertenencia vigente: 409 `ACCOUNT_INACTIVE` |
| GET | `/courses/{courseId}/accounts/me/movements?page&size&from&to&resource&movement_type&match&direction&min_amount&max_amount&group` | STUDENT (`accounting.coins-self.read`) | — | `app.accounts.queries-enabled` | Billetera del alumno (#574): sus asientos de monedas y vidas y sus movimientos de ítems en esta cohorte, del más nuevo al más viejo, paginados en el servidor. Mismos filtros y misma agrupación que los movimientos de la cohorte (abajo), sin `student_id` ni `requested_by`: el alumno sale de `X-User-Id` |
| GET | `/courses/{courseId}/accounts/me/economy-summary?from&to` | STUDENT (`accounting.coins-self.read`) | — | `app.accounts.queries-enabled` | Totales del alumno (#574): `coins_earned`, `coins_spent` y `lives_lost` del ledger dentro de la ventana (abierta si falta), más `total_balance`, `reserved_balance`, `available_balance`, `current_lives` y `active` de la cuenta hoy. Las mismas sumas que el resumen de la cohorte: una reversión cuenta del lado del asiento que revierte |
| GET | `/courses/{courseId}/accounts/{studentId}` | ADMIN, PROFESSOR, GESTOR (`accounting.accounts.read`) | — | `app.accounts.queries-enabled` | Estado de la cuenta de un alumno. PROFESSOR y GESTOR, además, tienen que estar asignados a esa cohorte según Cursos |
| GET | `/courses/{courseId}/accounts?page=0&size=500` | MS | `accounting.account.read` | `app.accounts.queries-enabled` | Página de alumnos activos con `student_id`, `total_lives_lost` y `never_lost_a_life`; envoltura `content`, `page`, `size`, `has_next` |
| GET | `/courses/{courseId}/accounts/{studentId}/public-detail` | MS | `accounting.account.read` | `app.accounts.queries-enabled` | Detalle público de un alumno de la cohorte |
| GET | `/courses/{courseId}/economy/summary?from&to` | ADMIN, PROFESSOR, GESTOR (`accounting.cohort-economy.read`) | — | `app.accounts.queries-enabled` | Resumen económico de la cohorte (tpi-accounting#373), solo agregados: cuentas (`total`, `active`), monedas (`earned`, `spent`, `in_circulation`, `reserved`, `average_per_student`) vidas (`lost_total`, `students_without_lives`, `average_per_student`) e ítems de las cuentas activas por estado hoy (`items`: `available`, `equipped`, `reserved`, `consumed`, `revoked`; la ventana no se le aplica). `from`/`to` acotan solo lo que sale del ledger. PROFESSOR y GESTOR tienen que estar asignados a la cohorte según Cursos; para ADMIN, Cursos confirma que la cohorte es de su organización. Detalle en `accounting-modelo.md`, "Resumen económico por cohorte" |
| GET | `/courses/{courseId}/economy/students/{studentId}/summary?from&to` | ADMIN, PROFESSOR, GESTOR (`accounting.cohort-economy.read`) | — | `app.accounts.queries-enabled` | Los mismos totales que `me/economy-summary`, de un alumno de la cohorte, para que el panel docente pagine sus movimientos (#574). Mismo acceso que los movimientos de la cohorte. Alumno sin cuenta en la cohorte: 404 `ACCOUNTING_ACCOUNT_NOT_FOUND` |
| GET | `/courses/{courseId}/economy/timeline?granularity=week&from&to` | ADMIN, PROFESSOR, GESTOR (`accounting.cohort-economy.read`) | — | `app.accounts.queries-enabled` | La misma economía por período (`day`, `week` ISO por defecto, `month`): `points` con `period`, `coins_earned`, `coins_spent`, `lives_lost`, del más viejo al más nuevo. `granularity` inválida o ventana invertida: 400 `INVALID_QUERY` |
| GET | `/courses/{courseId}/economy/movements?page&size&from&to&resource&movement_type&student_id&requested_by&match&direction&min_amount&max_amount&group` | ADMIN, PROFESSOR, GESTOR (`accounting.cohort-economy.read`) | — | `app.accounts.queries-enabled` | Movimientos de todas las cuentas de la cohorte, de solo lectura: monedas, vidas y el historial de ítems, del más nuevo al más viejo. Cada fila trae `resource`, `student_id` y la misma entrada que devuelve el historial de ese alumno (`coins`, `lives` o `item`); `requested_by_role` en una reversión o un ajuste manual, y `requested_by` en un ajuste manual. Filtros opcionales y repetibles; `requested_by` deja solo lo que hizo esa persona, así que nunca trae ítems. Cada fila trae `transaction_ref`; con `group=transaction` la página trae transacciones enteras y los totales cuentan transacciones (#456). Desde la #574: `match=any` combina `resource` y `movement_type` con un O (por defecto, `all`, tienen que cumplirse los dos); `direction` (`credit` o `debit`) mira el signo del asiento de monedas, o del neto de la transacción con `group=transaction`, y un movimiento sin monedas nunca coincide; `min_amount` y `max_amount` acotan, inclusive, el monto absoluto de monedas de la misma forma. Valor inválido o página mayor a 100: 400 `INVALID_QUERY`. Detalle en `accounting-modelo.md`, "Movimientos de una cohorte" |
| POST | `/courses/{courseId}/coin-grants` | ADMIN, PROFESSOR (`accounting.coins.grant`) | — | `app.coins.grant.enabled` | Mueve monedas a mano a un alumno o a una lista, con un concepto. Quién puede sale de `app.coins.grant.*` y el tope del monto, del parámetro `t08.coin_grants.max_amount`; un PROFESSOR tiene que estar asignado a la cohorte (nunca GESTOR ni `PROFESSOR_READ_ONLY`) y un ADMIN, ser de su organización. 201, o 200 en un reintento con el mismo `grant_id`. Ver `coins-reference.md`, 12 |
| GET | `/courses/{courseId}/coin-grants/policy` | ADMIN, PROFESSOR (`accounting.coins.grant`) | — | `app.coins.grant.enabled` | Qué está habilitado para quien pregunta, con el tope vigente y los conceptos, para que el front muestre solo eso. Un 403 significa que no puede hacerlo en esa cohorte |
| GET | `/coin-grants/entries?page&size&course_id&requested_by&student_id&operation&voided&from&to` | ADMIN (`accounting.economy.read`) | — | `app.coins.grant.enabled` | Ajustes manuales de todas las cohortes de la organización, una fila por alumno, del más nuevo al más viejo, con su estado de anulación (sale del asiento de reversión, nunca de modificar el ajuste). Valor inválido o página mayor a 100: 400 `INVALID_QUERY`. Ver `coins-reference.md`, 12 |
| GET | `/courses/{courseId}/accounts/balances?page&size&student_id&status` | ADMIN, PROFESSOR (`accounting.coins.grant`) | — | `app.coins.grant.enabled` | Saldos de las cuentas de la cohorte para el panel de monedas manuales: `student_id`, `status`, `total_balance`, `available_balance` (calculado: total menos reservado) y `reserved_balance`, ordenados por alumno. `status` `ACTIVE` por defecto. Misma autorización que `POST .../coin-grants`. El listado de la misma cohorte que usa el ranking es solo para servicios. Página de hasta 100 |
| POST | `/courses/{courseId}/coin-grants/entries/{ledgerEntryId}/void` | ADMIN, o el PROFESOR que hizo el ajuste (`accounting.coins.grant`) | — | `app.coins.grant.enabled` | Anula un ajuste manual de la cohorte: escribe un `COINS_REVERSAL` que apunta al ajuste (sale `MOVEMENT_REVERSED`) y responde el ajuste marcado como anulado; el ajuste nunca se modifica. Cuerpo `{void_id, reason?}`. 201, o 200 en un reintento con el mismo `void_id`. Rechazos: 404 `ACCOUNTING_COIN_GRANT_ENTRY_NOT_FOUND`, 409 `ALREADY_VOIDED`, `VOID_ID_CONFLICT` o `COHORT_ARCHIVED`, 422 `VOID_INSUFFICIENT_BALANCE` o `VOID_BALANCE_OVERFLOW`, 403 `VOID_NOT_AUTHOR` si un profesor anula un ajuste de otra persona (todos con prefijo `ACCOUNTING_COIN_GRANT_`) |
| GET | `/coin-grants/policy` | ADMIN (`accounting.coins.grant`) | — | `app.coins.grant.enabled` | La policy de la organización, para mostrar el botón del admin antes de elegir el curso: la misma de una cohorte más `can_void` (`true`: el ADMIN puede anular). 403 si no es ADMIN o si ADMIN no puede hacer ajustes |
| GET | `/economy/summary?from&to` | ADMIN (`accounting.economy.read`) | — | `app.accounts.queries-enabled` | Resumen económico de la organización de quien llama (tpi-accounting#374; no hay total de toda la plataforma): los mismos bloques que el de la cohorte, sumados sobre todas las cohortes de la organización, más `cohorts.with_accounts`, sin `course_id` ni ningún id. Cada total es la suma exacta de los resúmenes por cohorte; los promedios usan todas las cuentas activas. Detalle en `accounting-modelo.md`, "Resumen económico de la plataforma" |

## Alumno sin cuenta (criterio común, 2026-10-28)

Toda consulta de un alumno puntual responde igual cuando ese alumno no tiene cuenta en la
cohorte:

- Rutas `/me/...`: `404` `ACCOUNTING_ACCOUNT_PROVISIONING`, como `GET /accounts/me`. El alumno
  puede estar matriculado y la cuenta todavía no creada (se crea con el evento de Cursos).
- Rutas `/{studentId}/...`: `404` `ACCOUNTING_ACCOUNT_NOT_FOUND`.
- Una página o lista vacía significa siempre que la cuenta existe y no tiene filas.

## Monedas

| Método | Ruta | Rol | Scope | Flag | Qué devuelve |
|---|---|---|---|---|---|
| GET | `/courses/{courseId}/accounts/me/coins-movements` | STUDENT (`accounting.coins-self.read`) | — | `app.coins.history.enabled` | Historial paginado de monedas del alumno |
| GET | `/courses/{courseId}/accounts/{studentId}/coins-movements` | ADMIN (`accounting.coins.read`) | — | `app.coins.history.enabled` | El mismo historial, de cualquier alumno |
| GET | `/courses/{courseId}/coins-reconciliation?batchSize` | ADMIN (`accounting.reconciliation.read`) | — | `app.coins.reconciliation.enabled` | Conciliación de la cohorte contra `coins_ledgers`, de a `batchSize` cuentas (1 a 500, 200 por defecto): cada lote se lee sin lock y lo que no cuadra se confirma con lock (#528). Solo diagnostica. Ver `coins-reference.md`, 5 |

Parámetros de los dos historiales: `page` (desde 0), `size` (por defecto 20, **máximo 100**: un
valor mayor responde 400), `from` y `to` (ISO-8601 con zona; `from` incluido, `to` excluido).
La conciliación acepta `batchSize` de 1 a 500 (por defecto 200).

## Holds de monedas

| Método | Ruta | Rol | Scope | Flag | Qué devuelve |
|---|---|---|---|---|---|
| GET | `/courses/{courseId}/accounts/me/coin-holds` | STUDENT (`accounting.coins-self.read`) | — | `app.holds.queries.enabled` | Holds activos del alumno |
| GET | `/courses/{courseId}/accounts/{studentId}/coin-holds` | ADMIN (`accounting.coins.read`) | — | `app.holds.queries.enabled` | Holds activos de cualquier alumno |
| GET | `/holds/{holdId}` | MS | `accounting.account.read` | `app.holds.queries.enabled` | Estado de un hold en cualquier estado, para la conciliación de Mercado y la verificación de LLM (Créditos de IA, #434): además de monto, estado y vencimiento, `organization_id`, `student_id`, `course_id`, `offer_id` y `credits_quantity` (estos dos en `null` si Mercado no los mandó). Uno de otra organización responde 404, como uno inexistente |
| GET | `/holds?course_id=&student_id=&order_id=` | MS | `accounting.account.read` | `app.holds.queries.enabled` | El hold de una orden en cualquier estado, con los mismos campos, para quien perdió el `hold_id` (Mercado antes de cancelar una reserva en LLM, #434). Una orden tiene a lo sumo un hold por cuenta. 404 si no existe la cuenta o su hold de esa orden (también si es de otra organización), 400 si falta un parámetro |
| POST | `/courses/{courseId}/coin-holds` | MS | `accounting.hold.write` | `app.holds.http.enabled` | Crea un hold de monedas de forma sincrónica para una orden de compra directa (`DIRECT_PURCHASE`). Cuerpo: `request_id`, `student_id`, `order_id`, `order_type`, `amount`, `offer_id` (opcional), `credits_quantity` (opcional). Responde 201 en la primera llamada y 200 en reintento con el mismo `request_id`. La organización sale de `X-Organization-Id` y el emisor de la identidad autenticada del servicio. Un `order_type` desconocido o distinto de `DIRECT_PURCHASE` y un `amount` no positivo, con más de 2 decimales o fuera de `DECIMAL(12,2)` son 422 y quedan registrados para el reintento. `amount` es decimal (nunca se trunca) y `credits_quantity` un entero estricto: un decimal o un texto ahí es 400. Repetir el `request_id` con otro cuerpo es 409 `REQUEST_ID_CONFLICT`. No escribe `HOLD_CREATED` ni `HOLD_REJECTED` al outbox |
| POST | `/holds/{holdId}/confirm` | MS | `accounting.hold.write` | `app.holds.http.enabled` | Confirma un hold sincrónicamente. Cuerpo: `request_id`, `settlement` (opcional). Responde 200 en la primera llamada y en reintento con el mismo `request_id`. Un hold de otra organización responde 404, como uno inexistente. Debita la cuenta y publica `BALANCE_DEBITED` al outbox; no publica `HOLD_CONFIRMED` |

Los holds de compras directas (`DIRECT_PURCHASE`) pueden crearse y confirmarse sincrónicamente vía HTTP con el flag `app.holds.http.enabled=true` (apagado en el perfil base, prendido en `dev` y en prod; en prod se apaga sin un build con `APP_HOLDS_HTTP_ENABLED=false`). Es una decisión de contrato entre Mercado y Accounting, aprobada en #500. Las liberaciones, aumentos y las demás operaciones de hold (subastas y metas colectivas) se realizan por eventos (`accounting.events`). El scope `accounting.hold.write` está otorgado a `market-service` en el registro de la plataforma (tpi-system-compose#377).
Ver [holds de monedas](coin-holds-reference.md).

## Vidas

| Método | Ruta | Rol | Scope | Flag | Qué devuelve |
|---|---|---|---|---|---|
| GET | `/courses/{courseId}/accounts/me/lives-movements` | STUDENT (`accounting.lives-self.read`) | — | `app.lives.history.enabled` y `app.accounts.queries-enabled` | Historial paginado de vidas del alumno |
| GET | `/courses/{courseId}/accounts/{studentId}/lives-movements` | ADMIN (`accounting.lives.read`) | — | los mismos dos | El mismo historial, de cualquier alumno |
| GET | `/courses/{courseId}/accounts/{studentId}/lives-availability` | MS o ADMIN (`accounting.lives.read` para ADMIN) | `accounting.account.read` (solo para MS) | `app.lives.availability.enabled` | Consulta liviana de vidas para el Gate de Roadmap |
| GET | `/courses/{courseId}/accounts/{studentId}/challenges/{attemptId}/life-outcome` | MS o ADMIN (`accounting.lives.read` para ADMIN) | `accounting.account.read` (solo para MS) | `app.challenges.life-outcomes.enabled` | Efecto de vidas que Accounting asentó para un intento (delta, neto, motivo, versión y estado). Respaldo de conciliación de Motor; 404 si la cuenta o el intento no existen |
| GET | `/courses/{courseId}/accounts/{studentId}/challenges/{attemptId}/economic-outcome` | MS o ADMIN (`accounting.lives.read` para ADMIN) | `accounting.account.read` (solo para MS) | `app.challenges.life-outcomes.enabled` | Foto económica de un intento: vidas, monedas (neto de rectificaciones y reversiones) e ítems con su estado (`PENDING`, `UNKNOWN`, `CONFIRMED`), más la cuenta actual (`account_now`). `max_lives` sale `null` si Cursos no responde. 404 si la cuenta no existe |
| GET | `/courses/{courseId}/lives-reconciliation?batchSize` | ADMIN (`accounting.reconciliation.read`) | — | `app.lives.reconciliation.enabled` | Conciliación de la cohorte contra `lives_ledgers`, de a `batchSize` cuentas (1 a 500, 200 por defecto): cada lote se lee sin lock y lo que no cuadra se confirma con lock. Solo diagnostica |
| GET | `/life-holds/{lifeHoldId}` | MS | `accounting.account.read` | `app.lifeholds.enabled` | Estado de un hold de vida |

El historial de vidas usa los mismos parámetros que el de monedas (`page`, `size` hasta 100,
`from`, `to`). La conciliación, `batchSize` de 1 a 500.

## Desafíos

| Método | Ruta | Rol | Scope | Flag | Qué hace |
|---|---|---|---|---|---|
| POST | `/courses/{courseId}/chest-rewards` | MS | `accounting.reward.write` | `app.coins.writer.enabled` | Acredita la recompensa del cofre ya validada. Cuerpo: `student_id`, `attempt_id` (UUID), `amount` (positivo, hasta 2 decimales). La organización sale del header `X-Organization-Id` que escribe el Gateway; una cuenta de otra organización da 404. Responde 201 `APPLIED` o, en un reintento con los mismos datos, 200 `ALREADY_APPLIED` con `ledger_entry_id`, `attempt_id`, `student_id`, `course_id`, `amount`, `balance_after` (el saldo que dejó ese asiento) y `credited_at`. Errores: 400 `VALIDATION_ERROR` o `BAD_REQUEST`, 401, 403 sin el scope o sin organización, 404 `ACCOUNTING_ACCOUNT_NOT_FOUND`, 409 `ACCOUNTING_ACCOUNT_INACTIVE` y 409 `ACCOUNTING_CHEST_ATTEMPT_CONFLICT` si el `attempt_id` ya se usó con otros datos, también en otra organización, 400 `ACCOUNTING_CHEST_REWARD_AMOUNT_TOO_LARGE` si `amount` supera `app.coins.chest-reward.max-amount` (100.000 por defecto) y 422 `ACCOUNTING_CHEST_REWARD_BALANCE_OVERFLOW` si el saldo pasaría de 9.999.999.999,99. Los dos topes se controlan después de buscar el intento: un reintento de un premio ya acreditado responde 200 `ALREADY_APPLIED` igual. No toca vidas, ítems, XP ni progreso |
| POST | `/courses/{courseId}/challenge-reservations` | MS | `accounting.reservation.write` | `app.challenges.reservations.enabled` | Lo llama Motor al iniciar un intento: reserva la vida y los ítems equipados. Sus errores salen como `{reason, code, message}`, no como `ErrorApi` (ver [Errores comunes](#errores-comunes)); sin vidas disponibles responde 409 con `reason` `INSUFFICIENT_LIVES`. El protocolo de reserva es único (un hold por cuenta e intento, ver `accounting-modelo.md`, 4.b.b.b). Los campos `pinned_item_instance_ids` y `reservation_generation` del protocolo de rondas descartado (issue #513) ya no existen: si un cuerpo los trae, se ignoran |

La liquidación del intento no es HTTP: llega como `CHALLENGE_COMPLETED` o `CHALLENGE_ABORTED` en
`challenges.events`, y solo se lee con `accounting.messaging.consumers-enabled=true`.

## Inventario

| Método | Ruta | Rol | Scope | Flag | Qué devuelve |
|---|---|---|---|---|---|
| GET | `/courses/{courseId}/accounts/me/items?status` | STUDENT (`accounting.inventory-self.read`) | — | `app.inventory.queries.enabled` | Ítems del alumno, del más nuevo al más viejo. `status` (repetible: `AVAILABLE`, `EQUIPPED`, `RESERVED` o `CONSUMED`) filtra por estado; sin él trae todos menos `REVOKED`. Un boost por tiempo trae `duration_minutes` y `expires_at` nulo hasta que se equipa por primera vez (#584) |
| GET | `/courses/{courseId}/accounts/{studentId}/items?status` | ADMIN (`accounting.inventory.read`) | — | `app.inventory.queries.enabled` | Lo mismo para cualquier alumno |
| GET | `/courses/{courseId}/accounts/{studentId}/items-history` | ADMIN (`accounting.inventory.read`) | — | `app.inventory.queries.enabled` | Historial paginado de ítems (`page`, `size` por defecto 20, máximo 100) |
| GET | `/courses/{courseId}/accounts/me/items-movements` | STUDENT (`accounting.inventory-self.read`) | — | `app.inventory.queries.enabled` | Movimientos de ítems del alumno (compra, cargas gastadas y devueltas, revocación). `page`, `size` (20, máximo 100), `from`, `to`. Sin cuenta: `404` `ACCOUNTING_ACCOUNT_PROVISIONING` |
| GET | `/courses/{courseId}/accounts/{studentId}/items-movements` | ADMIN (`accounting.inventory.read`) | — | `app.inventory.queries.enabled` | Lo mismo para cualquier alumno; auditado como `ITEMS_MOVEMENTS_QUERY`. Cuenta inexistente: `404` `ACCOUNTING_ACCOUNT_NOT_FOUND` |
| GET | `/courses/{courseId}/accounts/{studentId}/equip-summary` | MS, ADMIN o STUDENT (`accounting.inventory-summary.read` para ADMIN y STUDENT) | `accounting.account.read` (solo para MS) | `app.inventory.queries.enabled` | Resumen de lo equipado. Un servicio exige `MS` con `accounting.account.read`; `ADMIN` y `STUDENT` pasan sin scope |
| PUT | `/courses/{courseId}/accounts/me/items/equipped` | STUDENT (`accounting.inventory.write`) | — | `app.inventory.equipment.enabled` | Reemplaza la selección de ítems equipados del alumno, cada uno con su fila de la mochila (`PRACTICAL`, `THEORETICAL` o `ALL_CHALLENGES`), que decide en qué desafíos entra; en un examen solo entran los ítems con `usable_in_exams` |

Estados y reglas de cada ítem: [inventario](persona-5-inventario.md).

## Auditoría

| Método | Ruta | Rol | Scope | Flag | Qué devuelve |
|---|---|---|---|---|---|
| GET | `/courses/{courseId}/accounts/{studentId}/audit-trail` | ADMIN (`accounting.audit.read`) | — | `app.audit.query.enabled` | Líneas de auditoría de la cuenta del alumno en esa cohorte (`audit_entries`): quién hizo qué, sobre qué y con qué resultado. Paginado, de la más nueva a la más vieja. Cuenta inexistente: `404` `ACCOUNTING_ACCOUNT_NOT_FOUND` |

Usa los mismos parámetros que los historiales (`page`, `size` hasta 100, `from`, `to`). Cada
consulta deja su propia línea `AUDIT_TRAIL_QUERY`, que aparece en la consulta siguiente. Las
líneas sin cuenta (jobs de cohorte, rechazos antes de encontrar la cuenta) no salen acá. Cada
entrada trae `trace_id` y `request_id` para ir a los logs de su pedido. Detalle en
[auditoría](../observability/audit.md); la prueba por el Gateway, en
[audit-trail-mesh.md](../runbooks/audit-trail-mesh.md).

## Salud

| Método | Ruta | Rol | Flag | Qué devuelve |
|---|---|---|---|---|
| GET | `/api/accounting/public/ping` | ninguno | — | Solo el estado agregado de Actuator (`UP` o `DOWN`). Lo usa `tpi-system-compose` para verificar el alta en el Gateway |

Actuator (`/actuator/health`, `/actuator/prometheus`) responde en el puerto de management `8091`,
que nunca se publica.

## Errores comunes

Todos salen con el mismo cuerpo (`ErrorApi`: `status`, `error`, `message`, `path`, `request_id` y
`validation_errors`), sin detalles internos, **salvo `POST .../challenge-reservations`**, que por
contrato con Motor responde `{reason, code, message}` (`ChallengeReservationExceptionHandler`). Sus
motivos van en la segunda tabla; el `code` de cada uno, en `docs/api_doc/error-catalog.md`.

| Estado | `error` | Cuándo |
|---|---|---|
| 400 | `VALIDATION_ERROR`, `INVALID_QUERY`, `INVALID_PARAMETER`, `INVALID_REQUEST_BODY` | Parámetros fuera de rango (por ejemplo `size` mayor a 100), fechas mal formadas o un cuerpo que no se puede leer |
| 401 | `UNAUTHENTICATED` | El pedido llegó sin una identidad coherente del Gateway |
| 403 | `ACCESS_FORBIDDEN` | El rol no alcanza, o la capa 2 lo rechaza (un alumno pidiendo otra cuenta, un profesor de otra cohorte) |
| 404 | `ACCOUNT_NOT_FOUND` | La cuenta de ese alumno en ese curso no existe. No es lo mismo que una ruta apagada |
| 404 | `HOLD_NOT_FOUND` | `GET /holds/{holdId}` con un id que no existe |
| 404 | `RESOURCE_NOT_FOUND` | La ruta no existe, casi siempre porque su flag está apagado |
| 409 | `ACCOUNT_INACTIVE` | La cuenta está dada de baja |
| 502 | `DEPENDENCY_ERROR` | El servicio llamado por el Gateway (Cursos, para autorizar) respondió algo que Accounting no puede usar |
| 503 | `DEPENDENCY_UNAVAILABLE`, `RESOURCE_BUSY`, `SERVICE_BUSY` | Cursos no respondió para autorizar, un lock de la base no se consiguió a tiempo, o no había una conexión libre a la base (los dos últimos con `Retry-After`) |

Motivos de `POST .../challenge-reservations`, en el campo `reason` (detalle en
[el modelo](../accounting-modelo.md), sección 4.b.b.b):

| Estado | `reason` | Cuándo |
|---|---|---|
| 400 | `INVALID_REQUEST` | El cuerpo no se puede leer o le falta un campo obligatorio, como `lifeAtStake` |
| 404 | `ACCOUNT_NOT_FOUND` | La cuenta no existe |
| 409 | `ACCOUNT_INACTIVE` | La cuenta está dada de baja |
| 409 | `INSUFFICIENT_LIVES` | No hay vidas disponibles para reservar |
| 409 | `CHALLENGE_ALREADY_RESOLVED` | Ya hay un hold para ese intento y ya no está `PENDING` |
| 409 | `ITEM_NOT_AVAILABLE` | Un ítem equipado dejó de estar disponible antes de reservarlo (por ejemplo, el alumno lo desequipó). No queda nada reservado |
| 409 | `RESERVATION_IN_PROGRESS` | Ya existe un hold para ese intento al insertarlo: para Motor significa "reintentá" |
