# Handoff al frontend: ajuste manual de monedas

> Fecha: 2026-11-06 · Servicio: Accounting (Tema 08) · Estado del backend: **en `develop`, prendido en prod** con `app.coins.grant.enabled` (apagado en el perfil base y en dev).
> Reglas del lado del back: [`coins-reference.md`](coins-reference.md), sección 12.
> Con el flag apagado (perfil base y dev), el endpoint responde **404**: ahí se puede probar contra un mock con el contrato de la sección 5.

## 1. Qué hace la funcionalidad

Un **profesor** de la cohorte o un **admin** acredita o descuenta monedas a mano:

- a **un alumno**,
- a una **lista de alumnos** que elige de la cohorte.

No hay una opción "a todos los alumnos". La casilla "Seleccionar todos" marca la lista y la operación viaja como una lista común (ver 5.2).

Cada ajuste lleva un **concepto predefinido** u **"Otro motivo"**, con una descripción propia. El monto es **libre**, con un tope que define el admin (ver 3.2).

## 2. Quién la ve

- Antes de mostrar el botón, pedir `GET /api/accounting/courses/{courseId}/coin-grants/policy`. Un 403 significa que esa persona no puede hacerlo en esa cohorte: ocultar el botón.
- Lo ven el **profesor asignado a la cohorte** y el **admin**. El `GESTOR` y el `PROFESSOR_READ_ONLY` no pueden.
- El que decide de verdad es el backend: si el POST responde 403, se muestra el mensaje de 7 y se cierra el panel.
- El botón no se muestra en una **cohorte archivada** (igual el backend la rechaza con 409).

La policy dice qué mostrar, sin escribir nada de esto a mano en el front:

```json
{
  "allowed_targets": ["SINGLE", "SELECTED"],
  "debit_enabled": true,
  "max_amount": 1000000,
  "max_students": 200,
  "concepts": [
    { "code": "CLASS_PARTICIPATION", "label": "Participación en clase", "operations": ["CREDIT"], "requires_reason": false },
    { "code": "CREDIT_CORRECTION", "label": "Corrección de una acreditación", "operations": ["DEBIT"], "requires_reason": false },
    { "code": "OTHER", "label": "Otro motivo", "operations": ["CREDIT", "DEBIT"], "requires_reason": true }
  ]
}
```

| Campo | Qué hacer |
|---|---|
| `allowed_targets` | Formas de elegir alumnos habilitadas |
| `debit_enabled` | Si es `false`, ocultar la pestaña "Ajuste" |
| `max_amount` | Tope vigente de la organización, inclusive. Mostrarlo junto al monto y validar antes de enviar |
| `max_students` | Tope de alumnos por operación (200 por defecto, #543). `null` significa sin tope, si el despliegue lo saca |
| `concepts` | Lista completa de conceptos. En cada pestaña, mostrar solo los que incluyan esa operación en `operations` |

## 3. UI

### 3.1 Botón

"Registrar movimiento", en la vista de la cohorte del docente, junto al dashboard económico que ya usa `GET /api/accounting/courses/{courseId}/economy/summary`. Abre el panel lateral.

### 3.2 Panel lateral

De arriba hacia abajo:

```
┌──────────────────────────────────────────┐
│ Registrar movimiento                 [X] │
│ [ Acreditación ]  [ Ajuste ]             │
├──────────────────────────────────────────┤
│ Motivo *     [ Seleccionar motivo     ▼] │
│ Descripción  [ solo con "Otro motivo" ]  │
│              23/100                      │
│ Monto *      [ 50,50            ]        │
│              Máximo por alumno: 100      │
├──────────────────────────────────────────┤
│ [🔍 Buscar por nombre o legajo        ]  │
│ [☐] Seleccionar todos            27/27   │
│ ──────────────────────────────────────── │
│ [☑] Pérez, Ana            Leg. 412345    │
│ [☐] Gómez, Luis           Leg. 409871    │
│                       (lista con scroll) │
├──────────────────────────────────────────┤
│ 2 alumnos seleccionados · Total 101,00   │
│             [Cancelar]  [Confirmar]      │
└──────────────────────────────────────────┘
```

**Pestañas**
- `Acreditación` manda `operation: "CREDIT"` y `Ajuste`, `operation: "DEBIT"`.
- Al cambiar de pestaña se vacía el motivo, porque cada una tiene su lista.

**Motivo**
- Sale de `concepts`, sin montos. El ejemplo del PO mostraba montos al lado de cada motivo ("Participación en clase · 5 coins"): **no se muestran ni se aplican**.
- Si el concepto trae `requires_reason: true`, aparece la descripción: obligatoria, de 1 a 100 caracteres, con contador. Lo que se escribe lo ve el alumno: pedir que no lleve datos personales.
- Con cualquier otro concepto no se manda `reason`.

**Monto**
- Campo numérico libre. Aceptar coma o punto como separador decimal y mandarlo como **número JSON** con punto.
- Reglas: mayor que 0, **hasta 2 decimales**, hasta `max_amount`.
- Es lo que recibe o pierde **cada** alumno. El tope se compara contra este número, no contra el total: 50 monedas a 30 alumnos pasan con un tope de 100.
- Sin flechas de incremento ni valor por defecto.
- Ninguna acreditación puede dejar el saldo de un alumno por encima de `9.999.999.999,99`: si a uno solo le pasaría, el backend rechaza toda la operación (`ACCOUNTING_COIN_GRANT_BALANCE_OVERFLOW`). El front no conoce los saldos: solo muestra el error.

**Buscador**
- Filtra la lista **en el cliente** por nombre, apellido o legajo (sin acentos y sin distinguir mayúsculas).
- Filtrar **no** cambia la selección: un alumno seleccionado que queda oculto sigue seleccionado. Mostrar siempre el contador total.

**Casilla "Seleccionar todos"**
- Sin texto en el buscador: marca a todos los alumnos de la lista.
- Con texto en el buscador: marca a todos los **resultados visibles**. Los demás conservan su estado.
- Estado intermedio cuando hay algunos marcados y otros no.
- Desmarcarla desmarca a los mismos que marcó.

**Pie del panel**
- Resumen vivo: "N alumnos seleccionados · Total X" (`total = monto × N`).
- "Confirmar" deshabilitado hasta que haya al menos 1 alumno, un monto válido, un motivo y, con "Otro motivo", la descripción.

### 3.3 Confirmación

Antes de mandar, un paso de confirmación dentro del panel o un diálogo:

> Vas a **acreditar** **50,50** monedas a **2** alumnos (total **101,00**).
> Motivo: "Participación en clase". Esta acción no se puede deshacer desde acá.

En un débito: "Vas a **descontar** …". Al entrar a este paso se genera el `grant_id` (ver 6).

### 3.4 Resultado

- **Éxito sin aislados:** "Se acreditaron 50,50 monedas a 27 alumnos." Cerrar el panel y refrescar saldos y ranking.
- **Éxito con aislados** (`skipped_count > 0`): no es un error, la operación se aplicó al resto. Mostrar "2 alumnos no recibieron el movimiento", con su nombre (cruzado por `student_id`) y el motivo:
  - `ACCOUNT_INACTIVE` → "Ya no está activo en el curso".
  - `ACCOUNT_NOT_FOUND` → "No tiene cuenta en este curso".
  - `INSUFFICIENT_AVAILABLE_BALANCE` → "No tiene monedas disponibles suficientes".
- **Error:** mensaje según 7, el panel queda abierto con los datos cargados.

### 3.5 Accesibilidad mínima

- El panel es un diálogo (`role="dialog"`, `aria-modal="true"`, título asociado con `aria-labelledby`).
- Foco al abrir en el primer campo; foco atrapado dentro del panel; `Esc` cierra; al cerrar, el foco vuelve al botón.
- Cada fila con su checkbox y su etiqueta (nombre + legajo) clickeable.
- Errores de campo asociados con `aria-describedby`; el resultado anunciado con `aria-live="polite"`.

## 4. De dónde sale la lista de alumnos

- **Accounting no tiene nombres ni legajos**: solo conoce el `student_id`.
- La lista sale de **Cursos**: `GET /api/course/course-cohorts/{id}/participants?role=STUDENT`, que el front ya usa. Si el legajo no viene ahí, cruzarlo por `student_id`.
- Accounting no expone el saldo de cada alumno para esta lista.

## 5. Contrato con Accounting

### 5.1 Llamada

```
POST /api/accounting/courses/{courseId}/coin-grants
Content-Type: application/json
```

Va con la sesión del usuario (cookie `fu_at`); el Gateway propaga la identidad y la organización. `courseId` es el id de la cohorte. Todos los campos en **snake_case**.

### 5.2 Cómo se arma `target` desde el panel

| Estado del panel al confirmar | `target` | `student_ids` |
|---|---|---|
| Exactamente 1 alumno seleccionado | `SINGLE` | `[ese id]` |
| 2 o más seleccionados, también con "Seleccionar todos" | `SELECTED` | Los ids seleccionados, sin repetir |

`ALL_ACTIVE` existe en el contrato pero está apagado: no usarlo. Con `SELECTED`, un alumno que se dio de baja después de cargar la lista vuelve en `skipped`.

### 5.3 Request

Con un concepto de la lista:

```json
{
  "grant_id": "6f1c2a0e-9b1d-4c1f-8a7e-2d3b4c5d6e7f",
  "operation": "CREDIT",
  "amount": 50.50,
  "concept": "CLASS_PARTICIPATION",
  "target": "SELECTED",
  "student_ids": ["a1b2…", "c3d4…"]
}
```

Con "Otro motivo":

```json
{
  "grant_id": "7a2d3b1f-0c2e-4d20-9b8f-3e4c5d6e7f80",
  "operation": "DEBIT",
  "amount": 10,
  "concept": "OTHER",
  "reason": "Descripción que escribe la persona",
  "target": "SINGLE",
  "student_ids": ["a1b2…"]
}
```

| Campo | Regla |
|---|---|
| `grant_id` | UUID v4. Ver 6 |
| `operation` | `CREDIT` o `DEBIT`. Sin el campo es `CREDIT` |
| `amount` | Siempre positivo, también en un débito |
| `concept` | Obligatorio. Un `code` de `concepts` que admita esa operación |
| `reason` | Solo con `requires_reason: true`. Con otro concepto es un 400 |
| `target` | `SINGLE` o `SELECTED` |
| `student_ids` | Según 5.2 |

### 5.4 Respuesta OK

`201 Created` la primera vez; `200 OK` si es un reintento del mismo `grant_id` (misma respuesta).

```json
{
  "grant_id": "6f1c2a0e-…",
  "course_id": "…",
  "operation": "CREDIT",
  "amount": 50.50,
  "target": "SELECTED",
  "applied_count": 1,
  "total_amount": 50.50,
  "applied": [
    { "student_id": "a1b2…", "ledger_entry_id": "…", "total_balance": 230.50 }
  ],
  "skipped_count": 1,
  "skipped": [
    { "student_id": "c3d4…", "reason": "ACCOUNT_INACTIVE" }
  ],
  "created_datetime": "2026-11-06T14:00:00Z"
}
```

- `total_balance` es el saldo total del alumno después del movimiento.
- Un débito nunca deja el saldo negativo, nunca toca monedas reservadas y nunca descuenta una parte: el alumno con menos disponible que `amount` queda en `skipped`.
- Traducir `skipped[].reason` por valor, sin mostrarlo crudo.

### 5.5 Errores

Todos con el cuerpo común (`application/problem+json`): leer **`code`**, nunca `message`. `type` es `about:blank`. La tabla completa está en `docs/api_doc/error-catalog.md`.

| HTTP | `code` | Cuándo |
|---|---|---|
| 400 | `VALIDATION_ERROR` | Un campo inválido, con detalle en `errors[]`: `amount`, `concept` (desconocido, faltante o de la otra operación), `reason`, `student_ids`, `target` |
| 401 | genérico | Sesión vencida o sin identidad |
| 403 | genérico | No tiene permiso o no está asignado a la cohorte |
| 404 | genérico | Funcionalidad apagada, o la persona no tiene organización |
| 409 | `ACCOUNTING_COIN_GRANT_COHORT_ARCHIVED` | La cohorte está archivada |
| 409 | `ACCOUNTING_COIN_GRANT_ID_CONFLICT` | Se reusó un `grant_id` con otros datos (error del front) |
| 422 | `ACCOUNTING_COIN_GRANT_NO_ELIGIBLE_STUDENTS` | Ningún alumno pudo recibir el movimiento |
| 422 | `ACCOUNTING_COIN_GRANT_AMOUNT_LIMIT_EXCEEDED` | Supera el tope. Puede salir aunque el front haya validado, si el admin lo bajó: volver a pedir la policy |
| 422 | `ACCOUNTING_COIN_GRANT_BALANCE_OVERFLOW` | El saldo de algún alumno quedaría por encima del máximo. No se aplicó a nadie |
| 422 | `ACCOUNTING_COIN_GRANT_DEBIT_DISABLED` | Descontar está apagado |
| 422 | `ACCOUNTING_COIN_GRANT_TARGET_NOT_ALLOWED` | Esa forma de elegir alumnos está apagada |
| 422 | `ACCOUNTING_COIN_GRANT_TOO_MANY_STUDENTS` | Supera `max_students` |
| 503 | genérico | No se pudo verificar la asignación con Cursos |

## 6. Reintentos e idempotencia (importante: es dinero)

- Generar **un `grant_id`** (UUID v4, `crypto.randomUUID()`) al entrar a la confirmación y reutilizarlo en todo reintento de **esa** operación: timeout, error de red, 503, doble clic. El backend nunca aplica dos veces el mismo `grant_id`.
- Si la persona vuelve atrás y cambia algo (alumnos, monto, operación, concepto o descripción), se genera un `grant_id` **nuevo**.
- `200` = ya estaba aplicada: mostrar el resultado igual que un `201`.
- `409 ACCOUNTING_COIN_GRANT_ID_CONFLICT`: generar un id nuevo y volver a confirmar.
- Después de un 422 o del 409 de cohorte archivada, el `grant_id` no quedó usado.
- "Confirmar" deshabilitado y con indicador de carga mientras el pedido está en curso. No cerrar el panel hasta tener respuesta.

## 7. Mensajes sugeridos por error

| Caso | Mensaje |
|---|---|
| `VALIDATION_ERROR` | Error debajo de cada campo según `errors[]` |
| `ACCOUNTING_COIN_GRANT_COHORT_ARCHIVED` | "El curso está archivado: no se pueden mover monedas." |
| `ACCOUNTING_COIN_GRANT_NO_ELIGIBLE_STUDENTS` | "Ninguno de los alumnos elegidos puede recibir este movimiento." |
| `ACCOUNTING_COIN_GRANT_AMOUNT_LIMIT_EXCEEDED` | "El monto supera el máximo permitido por alumno." |
| `ACCOUNTING_COIN_GRANT_BALANCE_OVERFLOW` | "El monto es demasiado grande: el saldo de algún alumno superaría el máximo permitido. No se aplicó a nadie; corregí el monto." |
| `ACCOUNTING_COIN_GRANT_DEBIT_DISABLED` | "Descontar monedas no está habilitado." |
| `ACCOUNTING_COIN_GRANT_TARGET_NOT_ALLOWED` | "Esa forma de elegir alumnos no está habilitada." |
| `ACCOUNTING_COIN_GRANT_TOO_MANY_STUDENTS` | "Elegiste más alumnos de los permitidos." |
| `ACCOUNTING_COIN_GRANT_ID_CONFLICT` | (interno) regenerar `grant_id` y pedir confirmar de nuevo |
| 403 | "No tenés permiso para mover monedas en este curso." |
| 503 / error de red | "No pudimos completar la operación. Probá de nuevo." (reintentar con el **mismo** `grant_id`) |

Los textos van por i18n, en `es`, `en` y `pt`.

## 8. Quién configura el tope

No hace falta una pantalla nueva. El admin cambia **"Tope de monedas por ajuste"** (`t08.coin_grants.max_amount`) en los parámetros de Backoffice, por organización:

- Arranca en 1.000.000: en la práctica no hay límite hasta que el admin lo baje.
- Va de 1 a 1.000.000, en monedas enteras.
- Un cambio tarda hasta 5 minutos en verse y no afecta ajustes ya hechos.
- Vale para acreditar y para descontar, y también para el admin.

## 9. Listado de movimientos

El profesor y el admin ven los ajustes en `GET /api/accounting/courses/{courseId}/economy/movements`. La pantalla está en [`handoff-front-movimientos-docente.md`](handoff-front-movimientos-docente.md). Hay **una fila por alumno**: una operación a 30 alumnos son 30 filas.

| Lo que pide el PO | De dónde sale |
|---|---|
| Fecha | `coins.created_datetime`, en hora de Argentina y formato de 24 horas |
| Quién lo hizo | `requested_by` (UUID) cruzado con `GET /api/course/course-cohorts/{id}/participants`. Nunca mostrar el UUID. Sin coincidencia, por ejemplo un admin que no participa de la cohorte, mostrar `requested_by_role`: "Administrador" o "Profesor" |
| Alumno | `student_id` cruzado con los participantes |
| Cantidad | `coins.amount`: positivo si acredita, negativo si descuenta |
| Concepto o descripción | `coins.description`: el `label` del concepto o el texto de "Otro motivo" |

Filtro "Ajustes manuales": `movement_type=MANUAL_GRANT_CREDIT&movement_type=MANUAL_GRANT_DEBIT`.

`coins.source_reference_id` es el `grant_id`, el mismo para todos los alumnos de una operación. Sirve para agruparlos, pero no se muestra.

## 10. Qué ve el alumno

- En su historial aparece un movimiento con `movement_type` `MANUAL_GRANT_CREDIT` o `MANUAL_GRANT_DEBIT`, el monto y el concepto en `description`. No ve quién lo hizo. Hace falta una etiqueta para cada tipo.
- Cada ajuste es **un asiento nuevo en su historial**, permanente: no se edita ni se borra. Un ajuste equivocado se compensa con otro en sentido contrario.
- Recibe una notificación de Notifications cuando ellos la implementen (ver 12).

## 11. Pendientes que pueden cambiar este handoff

| Pendiente | Impacto en el front |
|---|---|
| Lista de conceptos | Se confirma con el PO. Como sale de `concepts`, un cambio no toca el front |
| Mostrar los ajustes aparte en el dashboard: hoy cuentan en `earned`, con su signo | Si se decide separarlos, el dashboard suma un campo |

## 12. Issue para `tpi-notifications` (texto propuesto)

**Título:** Accounting: `MANUAL_GRANT_CREDIT` y `MANUAL_GRANT_DEBIT` en `BALANCE_CREDITED` y `BALANCE_DEBITED`: aviso al alumno

Accounting va a permitir que un profesor o un admin mueva monedas a mano a un alumno o a una lista de alumnos de una cohorte. Cada alumno genera **un** evento en `accounting.events`, igual que un crédito de desafío. No cambia el sobre ni los campos: solo aparecen dos valores nuevos de `movement_type`, ya en nuestro AsyncAPI.

Pedimos:

1. Notificar al alumno (`student_id`) con el monto (`amount`, negativo en un débito) y el motivo (`description`).
2. Que un consumidor que no conozca el valor no rechace el evento.
3. Sumar los valores a `contratos-kafka` en la próxima versión.

A tener en cuenta: una lista grande genera muchos eventos casi juntos; `description` es el nombre de un concepto o un texto libre, y hay que mostrarlo escapado; `source_reference_id` es el `grant_id`, el mismo para todos los alumnos de la operación. El endpoint queda apagado hasta que confirmen.

## 13. Checklist del front

- [ ] Botón según la policy y oculto en cohorte archivada.
- [ ] Pestañas `Acreditación` y `Ajuste`, según `debit_enabled`.
- [ ] Motivos desde `concepts`, sin montos, y descripción obligatoria con `requires_reason`.
- [ ] Monto: mayor que 0, hasta 2 decimales, hasta `max_amount`, con coma o punto, enviado como número.
- [ ] Buscador por nombre o legajo, "Seleccionar todos" con estado intermedio y lista con scroll.
- [ ] Mapeo a `SINGLE` / `SELECTED` según 5.2.
- [ ] Confirmación con resumen y `grant_id` generado al entrar.
- [ ] Reintento con el mismo `grant_id`; nuevo si cambian los datos.
- [ ] Resultado con los alumnos de `skipped` y sus motivos traducidos.
- [ ] Errores por `code` según 7.
- [ ] Refrescar saldos y ranking después del éxito.
- [ ] Etiquetas de `MANUAL_GRANT_CREDIT` y `MANUAL_GRANT_DEBIT`.
- [ ] Filtro "Ajustes manuales" y nombre de quién hizo el ajuste en el listado.
- [ ] Accesibilidad del panel (3.5).
