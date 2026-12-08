# Resultados: auditoría y retención contra la plataforma (HU94 T08)

| Dato | Valor |
|---|---|
| Fecha y hora (con zona) | 2026-10-25, 14:36 a 14:55 -03:00 |
| Quién ejecutó | Aylen (con Claude Code) |
| Commit de `develop` en la instancia local | `f32cc909` ("Merge pull request #389 from 2026-P4-BE/feature/platform-economy-summary") |
| Ping al Gateway oficial (1.2) | 200 |
| ¿La instancia local se registró en Eureka? | No. En `ACCOUNTING-SERVICE` figura solo `accounting-service:8090` (`accounting-service.tail767776.ts.net`); esta máquina es `DESKTOP-KQVHO1I` |
| Parte C: commit de la instancia oficial | NO INFORMADO (no se pidió a quien la tiene; solo se ejecutó G3, que no depende del código de Accounting) |

## Resumen

| # | Caso | Resultado | Una línea |
|---|---|---|---|
| 1 | ADMIN consulta | ✅ | 200 con `content`, `page`, `size`, `total_elements`, `total_pages` en snake_case |
| 2 | ADMIN ve su consulta anterior, con el `trace_id` del `traceparent` | ✅ | La primera entrada es el `AUDIT_TRAIL_QUERY` del caso 1, con su `request_id` y los 32 caracteres del medio del `traceparent` |
| 3 | ALUMNO → 403 | ✅ | `problem+json`, `code` = `FORBIDDEN`, `error` = `ACCESS_FORBIDDEN`, los 14 campos presentes |
| 4 | PROFESOR → 403 | ✅ | Idéntico al caso 3 |
| 5 | Servicio → 403 | ✅ | Idéntico al caso 3: un servicio no es ADMIN |
| 6 | Sin identidad → 401 | ✅ | `code` = `UNAUTHENTICATED`, con `request_id` |
| 7 | `X-User-Id` inválido → 401 | ✅ | Igual que el caso 6: un `X-User-Id` que no es UUID deja el pedido sin identidad |
| 8 | `size=abc` → 400 | ✅ | `code` = `VALIDATION_ERROR` (ver observaciones 4 y 5) |
| 9 | Alumno sin cuenta → página vacía | ✅ | 200 con `content` vacío, nunca un error |
| 10 | `from`/`to`/`size` | ✅ | 200, 2 entradas, `total_elements` 3 y `total_pages` 2 |
| A-C | Correlación `trace_id` → logs y `audit_entries` (2.1) | ✅ | La línea `AUDIT` aparece con su `requestId`; los rechazos no dejan auditoría; una fila por consulta exitosa |
| B1 | Métricas de tamaño de auditoría | ✅ | `accounting_audit_table_rows` y `_bytes` presentes para las 16 tablas |
| B2 | Corridas de retención (PAR-16 por el Gateway) | ✅ | Con el secret real, 2 corridas `completed`/`none`: leyó PAR-16 de Backoffice por el Gateway oficial y no borró nada (no hay cohortes archivadas hace años). La primera vuelta, sin secret, había dado `skipped`/`backoffice_unavailable` |
| G1 | Gateway: ADMIN → 200 | NO EJECUTADO | Sin sesión: requiere 2FA |
| G2 | Gateway: ALUMNO → 403 completo | NO EJECUTADO | Sin sesión: requiere 2FA |
| G3 | Gateway: sin sesión → 401 (¿Gateway o Accounting?) | ✅ | 401 respondido **por el Gateway**, no por Accounting (ver detalle) |

## Detalle por caso

### Caso 1
- `X-Request-Id` enviado: `t08-caso-1-1792949862`
- `traceparent` enviado: `00-000000000000000000000002beea2266-00f067aa0ba902b7-01`
- Status: `200`
- `Content-Type`: `application/json`
- `code` / `error`: n/a (respuesta exitosa)
- `request_id` recibido: n/a (el cuerpo de éxito no lo lleva)
- Cuerpo:
  ```json
  {"content":[],"page":0,"size":20,"total_elements":0,"total_pages":0}
  ```
  La base local arranca vacía, así que la primera consulta todavía no ve ninguna línea.

### Caso 2
- `X-Request-Id` enviado: `t08-caso-2-1792949863`
- `traceparent` enviado: `00-00000000000000000000000512f60667-00f067aa0ba902b7-01`
- Status: `200`
- `Content-Type`: `application/json`
- Cuerpo:
  ```json
  {"content":[{"id":"2b6710fd-c172-48f1-a0b8-c0c503dfacda","action":"AUDIT_TRAIL_QUERY","actor_type":"USER","actor":"11111111-1111-4111-8111-111111111111","actor_role":"ADMIN","reference":null,"result":"SUCCESS","reason":null,"details":{"to":null,"from":null,"page":"0","size":"20","courseId":"44444444-4444-4444-8444-444444444444","studentId":"22222222-2222-4222-8222-222222222222"},"trace_id":"000000000000000000000002beea2266","request_id":"t08-caso-1-1792949862","created_datetime":"2026-10-25T17:37:43.017028Z"},{"id":"3a8b0064-8e93-4ef7-9b3a-538eb22d4053","action":"AUDIT_TRAIL_QUERY","actor_type":"USER","actor":"11111111-1111-4111-8111-111111111111","actor_role":"ADMIN","reference":null,"result":"SUCCESS","reason":null,"details":{"to":null,"from":null,"page":"0","size":"20","courseId":"44444444-4444-4444-8444-444444444444","studentId":"22222222-2222-4222-8222-222222222222"},"trace_id":"000000000000000000000002beea224a","request_id":"t08-caso--1792949834","created_datetime":"2026-10-25T17:37:14.995451Z"}],"page":0,"size":20,"total_elements":2,"total_pages":1}
  ```
- La primera entrada es la del caso 1: `request_id` = `t08-caso-1-1792949862` ✅ y `trace_id` = `000000000000000000000002beea2266`, los 32 caracteres del medio del `traceparent` del caso 1 ✅.
- La segunda entrada (`t08-caso--1792949834`) es de una corrida previa del caso 1 con el helper sin corregir (observación 1).

### Caso 3
- `X-Request-Id` enviado: `t08-caso-3-1792949875`
- `traceparent` enviado: `00-0000000000000000000000076701ea73-00f067aa0ba902b7-01`
- Status: `403`
- `Content-Type`: `application/problem+json`
- `code` / `error`: `FORBIDDEN` / `ACCESS_FORBIDDEN`
- `request_id` recibido: `t08-caso-3-1792949875` (coincide con el enviado: sí)
- Campos que faltan en el cuerpo: ninguno (están los 14: `type`, `title`, `status`, `detail`, `instance`, `code`, `params`, `errors`, `timestamp`, `error`, `message`, `path`, `request_id`, `validation_errors`)
- Cuerpo:
  ```json
  {"type":"about:blank","title":"Forbidden","status":403,"detail":"Access denied","instance":"/api/accounting/courses/44444444-4444-4444-8444-444444444444/accounts/22222222-2222-4222-8222-222222222222/audit-trail","code":"FORBIDDEN","params":{},"errors":[],"timestamp":"2026-10-25T17:37:55.602511200Z","error":"ACCESS_FORBIDDEN","message":"Access denied","path":"/api/accounting/courses/44444444-4444-4444-8444-444444444444/accounts/22222222-2222-4222-8222-222222222222/audit-trail","request_id":"t08-caso-3-1792949875","validation_errors":{}}
  ```

### Caso 4
- `X-Request-Id` enviado: `t08-caso-4-1792949875`
- `traceparent` enviado: `00-000000000000000000000009bb0dce73-00f067aa0ba902b7-01`
- Status: `403`
- `Content-Type`: `application/problem+json`
- `code` / `error`: `FORBIDDEN` / `ACCESS_FORBIDDEN`
- `request_id` recibido: `t08-caso-4-1792949875` (coincide: sí)
- Campos que faltan: ninguno
- Cuerpo:
  ```json
  {"type":"about:blank","title":"Forbidden","status":403,"detail":"Access denied","instance":"/api/accounting/courses/44444444-4444-4444-8444-444444444444/accounts/22222222-2222-4222-8222-222222222222/audit-trail","code":"FORBIDDEN","params":{},"errors":[],"timestamp":"2026-10-25T17:37:55.902099200Z","error":"ACCESS_FORBIDDEN","message":"Access denied","path":"/api/accounting/courses/44444444-4444-4444-8444-444444444444/accounts/22222222-2222-4222-8222-222222222222/audit-trail","request_id":"t08-caso-4-1792949875","validation_errors":{}}
  ```

### Caso 5
- `X-Request-Id` enviado: `t08-caso-5-1792949876`
- `traceparent` enviado: `00-00000000000000000000000c0f19b274-00f067aa0ba902b7-01`
- Status: `403`
- `Content-Type`: `application/problem+json`
- `code` / `error`: `FORBIDDEN` / `ACCESS_FORBIDDEN`
- `request_id` recibido: `t08-caso-5-1792949876` (coincide: sí)
- Campos que faltan: ninguno
- Cuerpo:
  ```json
  {"type":"about:blank","title":"Forbidden","status":403,"detail":"Access denied","instance":"/api/accounting/courses/44444444-4444-4444-8444-444444444444/accounts/22222222-2222-4222-8222-222222222222/audit-trail","code":"FORBIDDEN","params":{},"errors":[],"timestamp":"2026-10-25T17:37:56.231202900Z","error":"ACCESS_FORBIDDEN","message":"Access denied","path":"/api/accounting/courses/44444444-4444-4444-8444-444444444444/accounts/22222222-2222-4222-8222-222222222222/audit-trail","request_id":"t08-caso-5-1792949876","validation_errors":{}}
  ```

### Caso 6
- `X-Request-Id` enviado: `t08-caso-6-1792949876`
- `traceparent` enviado: `00-00000000000000000000000e63259674-00f067aa0ba902b7-01`
- Status: `401`
- `Content-Type`: `application/problem+json`
- `code` / `error`: `UNAUTHENTICATED` / `UNAUTHENTICATED`
- `request_id` recibido: `t08-caso-6-1792949876` (coincide: sí)
- Campos que faltan: ninguno
- Cuerpo:
  ```json
  {"type":"about:blank","title":"Unauthorized","status":401,"detail":"Authentication is required","instance":"/api/accounting/courses/44444444-4444-4444-8444-444444444444/accounts/22222222-2222-4222-8222-222222222222/audit-trail","code":"UNAUTHENTICATED","params":{},"errors":[],"timestamp":"2026-10-25T17:37:56.524413900Z","error":"UNAUTHENTICATED","message":"Authentication is required","path":"/api/accounting/courses/44444444-4444-4444-8444-444444444444/accounts/22222222-2222-4222-8222-222222222222/audit-trail","request_id":"t08-caso-6-1792949876","validation_errors":{}}
  ```

### Caso 7
- `X-Request-Id` enviado: `t08-caso-7-1792949876`
- `traceparent` enviado: `00-000000000000000000000010b7317a74-00f067aa0ba902b7-01`
- Status: `401`
- `Content-Type`: `application/problem+json`
- `code` / `error`: `UNAUTHENTICATED` / `UNAUTHENTICATED`
- `request_id` recibido: `t08-caso-7-1792949876` (coincide: sí)
- Campos que faltan: ninguno
- Cuerpo:
  ```json
  {"type":"about:blank","title":"Unauthorized","status":401,"detail":"Authentication is required","instance":"/api/accounting/courses/44444444-4444-4444-8444-444444444444/accounts/22222222-2222-4222-8222-222222222222/audit-trail","code":"UNAUTHENTICATED","params":{},"errors":[],"timestamp":"2026-10-25T17:37:56.833870200Z","error":"UNAUTHENTICATED","message":"Authentication is required","path":"/api/accounting/courses/44444444-4444-4444-8444-444444444444/accounts/22222222-2222-4222-8222-222222222222/audit-trail","request_id":"t08-caso-7-1792949876","validation_errors":{}}
  ```

### Caso 8
- `X-Request-Id` enviado: `t08-caso-8-1792949888`
- `traceparent` enviado: `00-0000000000000000000000130b3d5e80-00f067aa0ba902b7-01`
- Status: `400`
- `Content-Type`: `application/problem+json`
- `code` / `error`: `VALIDATION_ERROR` / `INVALID_PARAMETER`
- `request_id` recibido: `t08-caso-8-1792949888` (coincide: sí)
- Campos que faltan: ninguno
- Cuerpo:
  ```json
  {"type":"about:blank","title":"Bad Request","status":400,"detail":"Invalid value for parameter 'size'","instance":"/api/accounting/courses/44444444-4444-4444-8444-444444444444/accounts/22222222-2222-4222-8222-222222222222/audit-trail","code":"VALIDATION_ERROR","params":{},"errors":[{"field":"size","code":"VALIDATION_INVALID_FORMAT","params":{}}],"timestamp":"2026-10-25T17:38:09.104006100Z","error":"INVALID_PARAMETER","message":"Invalid value for parameter 'size'","path":"/api/accounting/courses/44444444-4444-4444-8444-444444444444/accounts/22222222-2222-4222-8222-222222222222/audit-trail","request_id":"t08-caso-8-1792949888","validation_errors":{}}
  ```

### Caso 9
- `X-Request-Id` enviado: `t08-caso-9-1792949889`
- `traceparent` enviado: `00-0000000000000000000000155f494281-00f067aa0ba902b7-01`
- Status: `200`
- `Content-Type`: `application/json`
- Cuerpo:
  ```json
  {"content":[],"page":0,"size":20,"total_elements":0,"total_pages":0}
  ```
- La fila que deja en `audit_entries` tiene `account_id` en `NULL`, como dice el esperado.

### Caso 10
- `X-Request-Id` enviado: `t08-caso-10-1792949890`
- `traceparent` enviado: `00-000000000000000000000017b3552682-00f067aa0ba902b7-01`
- Status: `200`
- `Content-Type`: `application/json`
- Cuerpo:
  ```json
  {"content":[{"id":"1bb842de-658b-467d-adee-1788eb725abf","action":"AUDIT_TRAIL_QUERY","actor_type":"USER","actor":"11111111-1111-4111-8111-111111111111","actor_role":"ADMIN","reference":null,"result":"SUCCESS","reason":null,"details":{"to":null,"from":null,"page":"0","size":"20","courseId":"44444444-4444-4444-8444-444444444444","studentId":"22222222-2222-4222-8222-222222222222"},"trace_id":"00000000000000000000000512f60667","request_id":"t08-caso-2-1792949863","created_datetime":"2026-10-25T17:37:43.813691Z"},{"id":"2b6710fd-c172-48f1-a0b8-c0c503dfacda","action":"AUDIT_TRAIL_QUERY","actor_type":"USER","actor":"11111111-1111-4111-8111-111111111111","actor_role":"ADMIN","reference":null,"result":"SUCCESS","reason":null,"details":{"to":null,"from":null,"page":"0","size":"20","courseId":"44444444-4444-4444-8444-444444444444","studentId":"22222222-2222-4222-8222-222222222222"},"trace_id":"000000000000000000000002beea2266","request_id":"t08-caso-1-1792949862","created_datetime":"2026-10-25T17:37:43.017028Z"}],"page":0,"size":2,"total_elements":3,"total_pages":2}
  ```
- `size` = 2 respetado, `total_pages` = 2 (> 1), orden descendente por fecha.

### Caso G3 (parte C, sin sesión, contra el Gateway oficial)
- `X-Request-Id` enviado: `t08-gw-3-1792949920`
- URL: `http://localhost:3000/api/accounting/courses/<COURSE inventado>/accounts/<STUDENT inventado>/audit-trail` (ese `localhost:3000` es el edge local que sale al Gateway oficial por el tailnet; ver observación 2)
- Status: `401`
- `Content-Type`: `application/problem+json`
- **Quién respondió: el Gateway**, no Accounting. Tres señales: `type` es `https://tpi.utn.frc/errors/not-authenticated` (Accounting siempre manda `about:blank`), el cuerpo no trae `error`, `message`, `path` ni `validation_errors`, que Accounting sí incluye, y el header `Server: nginx/1.27.5` muestra que la respuesta no pasó del borde.
- Cuerpo:
  ```json
  {"type":"https://tpi.utn.frc/errors/not-authenticated","title":"Not authenticated","status":401,"detail":"The token is invalid or absent.","instance":"/api/accounting/courses/44444444-4444-4444-8444-444444444444/accounts/22222222-2222-4222-8222-222222222222/audit-trail","request_id":"t08-gw-3-1792949920","code":"UNAUTHENTICATED","params":{},"errors":[],"timestamp":"2026-10-25T17:38:41Z"}
  ```
- Dato útil: el Gateway **propaga el `X-Request-Id` que mandó el cliente**, así que la correlación sirve incluso cuando el pedido no llega a Accounting.

## Correlación (2.1)
- `trace_id` de la primera entrada del caso 2: `000000000000000000000002beea2266` (¿coincide con el `traceparent` del caso 1? **sí**)
- Línea de log encontrada:
  ```
  2026-10-25T14:37:43.011-03:00 INFO  AUDIT [traceId=000000000000000000000002beea2266 spanId=2c55789299f34ec5 requestId=t08-caso-1-1792949862] : AUDIT_TRAIL_QUERY actorType=USER actor=11111111-1111-4111-8111-111111111111 role=ADMIN accountId=b20a298d-d09a-11f1-962a-de13a2d12471 reference=- result=SUCCESS reason=- studentId=22222222-2222-4222-8222-222222222222 courseId=44444444-4444-4444-8444-444444444444 page=0 size=20 from=- to=-
  ```
- Búsqueda de auditoría de los rechazos (casos 3 a 8): **vacía**, como se esperaba (el `grep` corrió con los `X-Request-Id` ya corregidos; ver observación 1).
- Salida del SELECT de `audit_entries`:
  ```
  action             result   account_id                            trace_id                          request_id              created_datetime
  AUDIT_TRAIL_QUERY  SUCCESS  b20a298d-d09a-11f1-962a-de13a2d12471  000000000000000000000017b3552682  t08-caso-10-1792949890  2026-10-25 17:38:10.737006
  AUDIT_TRAIL_QUERY  SUCCESS  NULL                                  0000000000000000000000155f494281  t08-caso-9-1792949889   2026-10-25 17:38:09.623419
  AUDIT_TRAIL_QUERY  SUCCESS  b20a298d-d09a-11f1-962a-de13a2d12471  00000000000000000000000512f60667  t08-caso-2-1792949863   2026-10-25 17:37:43.813691
  AUDIT_TRAIL_QUERY  SUCCESS  b20a298d-d09a-11f1-962a-de13a2d12471  000000000000000000000002beea2266  t08-caso-1-1792949862   2026-10-25 17:37:43.017028
  AUDIT_TRAIL_QUERY  SUCCESS  b20a298d-d09a-11f1-962a-de13a2d12471  000000000000000000000002beea224a  t08-caso--1792949834    2026-10-25 17:37:14.995451
  ```
  Son 5 filas y no 4 porque la última es la corrida previa del caso 1 con el helper sin corregir (observación 1). Hay una fila por consulta de ADMIN que dio 200 y ninguna de los casos 3 a 8 ✅.

## Retención (parte B)

### Primera vuelta (sin `APP_CLIENT_SECRET`) — ❌, descartada
- Minutos desde el arranque hasta la medición: ~4 (arranque 14:36:22 -03, corrida del job 14:38:00 -03).
- `accounting_audit_retention_runs_total{reason="backoffice_unavailable",result="skipped"} 1.0`, el resto en 0.
- Líneas de log:
  ```
  2026-10-25T14:38:00.011-03:00 ERROR [...] RestGatewayClient : POST /api/users/public/auth/token on Identity (token for Backoffice) failed (CLIENT_NOT_CONFIGURED, no answer): APP_CLIENT_SECRET is empty. Identity has to issue the Accounting client (seed-service-client-v2.sh) and the secret has to reach the service
  2026-10-25T14:38:00.011-03:00 WARN  [...] AuditRetentionJob : Retencion de auditoria: Backoffice no contesto PAR-16, no se borra nada: ...APP_CLIENT_SECRET is empty...
  ```
- La corrida **ni siquiera llegó a Backoffice**: cortó al pedir el token de servicio, porque el
  `APP_CLIENT_SECRET` guardado en esta máquina estaba vacío. Fallo de preparación (paso 1.2), no del
  job, que hizo lo correcto: no borrar nada y dejar `skipped/backoffice_unavailable`.

### Segunda vuelta (con el secret real) — ✅
- Se cargó el `APP_CLIENT_SECRET` del cliente `accounting-service` (40 caracteres) en
  `<repo>/.tpi/platform/.env` (archivo ignorado por git) y se reinició la instancia:
  `Started Application in 23.926 seconds` a las 14:49:00 -03.
- Minutos desde el arranque hasta la medición: ~5 (dos corridas del cron de 2 minutos).
- Salida de `grep '^accounting_audit_retention'`:
  ```
  accounting_audit_retention_runs_total{reason="none",result="completed"} 2.0
  accounting_audit_retention_runs_total{reason="backoffice_unavailable",result="skipped"} 0.0
  accounting_audit_retention_runs_total{reason="invalid_parameters",result="skipped"} 0.0
  accounting_audit_retention_runs_total{reason="database",result="failed"} 0.0
  accounting_audit_retention_rows_total{table="audit_entries"} 0.0
  ... (0.0 en las 13 tablas que cubre el borrado)
  ```
- Líneas de log de las corridas: **ninguna**. Con el nivel raíz en `WARN`, una corrida exitosa no
  escribe nada: el `grep -i -E "retention|PAR-16|backoffice|GatewayCall|TOKEN_REJECTED"` sobre el log
  entero devuelve 0 líneas. La evidencia de que salió bien es la métrica `completed/none`, que solo
  se incrementa después de leer PAR-16 de Backoffice. (Vale anotarlo en el runbook: el paso 3.3 pide
  "los logs de las corridas", y cuando todo anda esos logs no existen.)
- **Las dos corridas leyeron PAR-16 de Backoffice por el Gateway oficial con el token de servicio de
  `accounting-service` y no borraron nada**, que es exactamente el resultado esperado: en esta base
  no hay ninguna cohorte archivada hace PAR-16 años.
- Dato extra: tras el reinicio, la métrica de tamaño volvió a medirse y ahora
  `accounting_audit_table_rows{table="audit_entries"} 5.0`, que son las 5 filas que dejó la parte A.
  Confirma lo que dice la nota de B1 sobre el momento en que se toma esa métrica.

### Métricas de tamaño (B1) — ✅
```
accounting_audit_table_rows{table="audit_entries"} 0.0
accounting_audit_table_rows{table="outbox_events_audit"} 2.0
... (16 tablas con rows y bytes; el resto en 0 filas y 32768 bytes, salvo inventory_item_transitions_audit con 49152)
accounting_audit_retention_rows_total{table="audit_entries"} 0.0
... (0.0 en las 13 tablas que cubre el borrado)
```
Nota sobre `accounting_audit_table_rows{table="audit_entries"} 0.0`: la métrica de tamaño se tomó a
los 10 s del arranque (`APP_AUDIT_SIZE_METRICS_INITIAL_DELAY=10000`) y no se vuelve a medir hasta la
hora siguiente (`fixed-delay` 3600000), así que no refleja las 5 filas que dejaron los casos. No es
un fallo, pero conviene saberlo antes de leer esa métrica como "estado actual".

## Observaciones

1. **Bug en el helper `caso()` de la sección 1.3 del runbook.** Está escrito
   `local n=$1 who=$2 url=$3 rid="t08-caso-$n-$(date +%s)"`: en bash las asignaciones de un mismo
   `local` no ven a las anteriores, así que `$n` sale vacío y todos los `X-Request-Id` quedan como
   `t08-caso--<epoch>`, sin el número de caso. Consecuencia directa: el `grep -E "t08-caso-([3-8])-"`
   de la sección 2.1 nunca encontraría nada y el chequeo "los rechazos no dejan auditoría" daría un
   falso ✅. Se corrigió partiendo la línea en dos (`local n=$1 who=$2 url=$3` y después
   `local rid=...`) y con eso se corrieron todos los casos. **Conviene arreglarlo en el runbook.**
   El `traceparent` no estaba afectado porque se arma en una línea aparte.
2. **`GATEWAY_URL` no fue el nombre del tailnet.** Esta máquina no tiene Tailscale instalado en
   Windows, así que `http://tpi-plataforma.tail767776.ts.net:8080` no resuelve desde el host. Se usó
   `http://localhost:3000`, que es el edge de `front-local` (sidecar `tailscale` + `nginx`) y hace de
   puente al mismo Gateway oficial. El ping de verificación dio 200 y G3 llegó al Gateway real, así
   que el destino es el mismo; cambia solo cómo se llega.
3. **Se corrió desde un worktree de `origin/develop`** (`f32cc909`) en `AppData\Local\Temp`, no
   cambiando de rama en el clon principal, para no tocar el trabajo en curso de
   `feature/identity-multiorg-adoption`. Es el mismo commit de `develop` que pide el paso 1.1.
4. **Caso 8: `validation_errors` viene vacío y el detalle del campo va en `errors`.** El cuerpo trae
   `errors: [{"field":"size","code":"VALIDATION_INVALID_FORMAT","params":{}}]` y
   `validation_errors: {}`. Cumple lo que pide el runbook (`code` = `VALIDATION_ERROR`), pero vale
   aclararlo por si alguien todavía lee el campo viejo: el detalle por campo ya solo está en `errors`.
5. **El `error` del caso 8 es `INVALID_PARAMETER`, no `VALIDATION_ERROR`.** Es coherente con el
   contrato (`code` es el estable para el front y `error` el código interno), pero son distintos
   entre sí, cosa que no pasa en los casos 3 a 7, donde `code` = `FORBIDDEN` va con
   `error` = `ACCESS_FORBIDDEN` y `code` = `UNAUTHENTICATED` con `error` = `UNAUTHENTICATED`.
6. **La instancia oficial de la mesh no es esta máquina.** El sidecar de Tailscale que quedó
   levantado acá es `accounting-service-1.tail767776.ts.net`, mientras que la instancia registrada en
   Eureka es `accounting-service.tail767776.ts.net`: el nombre corto ya lo tiene otro nodo. Ninguna
   parte de esta corrida tocó la instancia oficial.
7. **El health dio `DOWN` unos segundos durante el arranque** y pasó a `UP` apenas terminó
   (`Started Application in 62.328 seconds`). No afectó a ningún caso.
8. Los ids de alumno, curso y cuenta que aparecen en este archivo son los **inventados** de la parte A
   y la cuenta creada en el MySQL local descartable; no hay ningún dato real de la plataforma, ni
   cookies, ni tokens, ni el client secret.

## Hipótesis de quien ejecutó (opcional)

El `skipped/backoffice_unavailable` de la primera vuelta fue de entorno, no de código: el
`APP_CLIENT_SECRET` guardado en `~/.config/tpi-accounting/wtskill-platform.env.bak-prod` vino vacío y
en este clon no existe `.tpi/platform/.vault/`, así que el Vault Agent tampoco podía renderizarlo. El
job se comportó como corresponde (no borró nada y dejó el motivo), y con el secret correcto pasó a
`completed/none` en las dos corridas. Queda como aprendizaje de preparación, no como hallazgo: el
backup de `~/.config/tpi-accounting/` tiene la clave con valor vacío y conviene rellenarla ahí
también, porque es de donde la toma cualquier clon o worktree nuevo.

## Para Bruno: qué revisar

**No quedó ningún ❌.** Lo que sigue son mejoras del runbook y dudas menores de contrato, en orden
de utilidad:

1. **Runbook (no es código) — arreglar el helper de la sección 1.3** (observación 1). Tal como está,
   el chequeo de "los rechazos no dejan auditoría" de la sección 2.1 es un falso positivo. De paso:
   el paso 1.2 asume un `APP_CLIENT_SECRET` ya cargado y conviene que diga de dónde sacarlo y que la
   corrida pare ahí si está vacío, en vez de descubrirlo recién en las métricas; y el paso 3.3 pide
   "los logs de las corridas" de retención, que con el nivel raíz en `WARN` no existen cuando el job
   termina bien.
2. **Observaciones 4 y 5 (⚠️ menores, ninguna rompe el contrato):** decidir si `validation_errors`
   tiene que seguir saliendo vacío ahora que el detalle por campo vive en `errors`, y si la
   diferencia entre `code` = `VALIDATION_ERROR` y `error` = `INVALID_PARAMETER` del caso 8 es la
   deseada.

Las partes A y B dieron todo lo esperado: los 10 casos, los 14 campos del `ErrorApi` en los
rechazos, la correlación `traceparent` → `trace_id` → log → `audit_entries`, que los rechazos no
dejen auditoría, y las dos corridas de retención leyendo PAR-16 de Backoffice por el Gateway oficial
sin borrar nada. De la parte C se ejecutó G3.

## Revisión (Bruno, 2026-10-25)

HU94 T08 cerrada con esta corrida. Lo que quedó de "Para Bruno":

1. La guía de ejecución que citan las observaciones (secciones y pasos) no está en el repo: fue
   para esta corrida. Se corrigió fuera del repo con lo que marcan la observación 1 y el punto 1 de
   arriba, por si hay que repetirla.
2. Observaciones 4 y 5: es el comportamiento buscado. `INVALID_PARAMETER` y `INVALID_QUERY`
   comparten `code` = `VALIDATION_ERROR` (fila de `docs/api_doc/error-catalog.md`), y
   `validation_errors` es el campo viejo que se mantiene hasta que el front deje de leerlo; el
   detalle por campo está en `errors`. `audit-trail-mesh.md` ya lo dice en el esperado del caso.
