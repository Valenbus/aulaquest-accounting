# Acceso a consultas de cuentas

El Gateway debe ser el único ingreso a las rutas privadas y reemplazar los headers de identidad antes de reenviar la solicitud. El filtro local acepta `X-Principal-Type: user` con `X-User-Id` y `X-User-Roles`, o `X-Principal-Type: service` con `X-Service-Id` y `X-Service-Scopes`. Traduce `ALUMNO` a `STUDENT` y `PROFESOR` a `PROFESSOR`; conserva `ADMIN`, `GESTOR` y `MS`.

Los nombres de rol y esa traducción viven en un solo lugar, `configs.PlatformRoles` (#452). Los dos puntos de entrada la usan: `GatewayIdentityFilter` y la política legacy de `AuthzConfig`, que relee `X-User-Roles` crudo para `@RequirePermission` y además acepta minúsculas. Después de esos dos puntos el código solo ve los nombres de la plataforma (`STUDENT`, `PROFESSOR`, `ADMIN`, `GESTOR`, `MS`), así que no repite los alias en español. Los roles de membresía que contesta Cursos y el `actor_role` de los eventos de Motor son otros contratos y no salen de `PlatformRoles`, aunque se escriban igual.

Los roles de persona que el filtro reconoce son los cuatro del enum `Role` de `tpi-users`, que el Gateway propaga tal cual en `X-User-Roles`: `ADMIN`, `GESTOR`, `PROFESSOR` y `STUDENT`. `GESTOR` autentica (queda como `ROLE_GESTOR`) y puede usar la consulta de staff de cuentas cuando Cursos confirma `TEACHING`; los demás endpoints mantienen sus propias reglas.

El Gateway borra los headers de identidad que llegan y después inyecta un juego coherente. Por eso el filtro deja sin identidad (y la cadena responde 401) un juego que no lo es:

- `X-Principal-Type` con un valor que no es `user` ni `service`;
- `user` con un `X-User-Id` que no es un UUID, sin ningún rol conocido, o junto con `X-Service-Id` o `X-Service-Scopes`;
- `service` sin `X-Service-Id`, sin el scope `MS`, con un scope escrito como un rol (`ROLE_...`), o junto con `X-User-Id` o `X-User-Roles`.

`X-Service-Id` no se valida como UUID: es el client id del servicio (por ejemplo `accounting-service`). Cada rechazo deja un `WARN` con la causa, nunca con el valor del header.

## Organización

Desde la adopción multi-organización de Identidad (2026-10-21, plan en
[`identity-adoption-plan.md`](identity-adoption-plan.md)) cada pedido corre dentro de la
organización de quien llama, y cada cuenta guarda la suya (`student_accounts.organization_id`).

- **Única fuente: el header `X-Organization-Id`.** Lo escribe el Gateway desde el claim `org_id`
  del token, de una persona o de un servicio, y borra lo que haya mandado el cliente.
  `GatewayIdentityFilter` abre con él el `OrganizationContext` del pedido; un valor que no es UUID
  se ignora (queda un `WARN`, nunca el valor).
- **Persona sin organización:** `OrganizationContextInterceptor` responde el 404 de una ruta
  inexistente, antes del control de rol, para no revelar si el recurso existe.
- **Servicio sin organización:** 403 `ORGANIZATION_REQUIRED` (`code` `FORBIDDEN`, `type`
  `https://tpi.utn.frc/errors/organization-required`), también cuando el header llegó y no es UUID.
- **La query `organization_id` de un servicio solo se compara (P9):** ausente, pasa y decide el
  header; distinta del header, 403 `ORGANIZATION_MISMATCH` (`type`
  `https://tpi.utn.frc/errors/organization-mismatch`); no UUID, 400 `INVALID_PARAMETER`. Nunca es
  una fuente. Son los únicos dos errores con un `type` propio: el mismo slug en toda la plataforma.
- **Alcance de las consultas:** dentro de un contexto, las consultas por alumno, por id, el
  ranking y los lotes por cohorte solo ven filas de esa organización. Una cuenta de otra
  organización se lee igual que una inexistente (404 `ACCOUNTING_ACCOUNT_NOT_FOUND`).
- **Métrica:** `accounting.accounts.organization.assertion` cuenta cómo afirman la organización los
  servicios: `present`, `absent`, `mismatch`, `required` e `invalid`.
- **Llamadas salientes:** el token de servicio es por organización (proveedor del
  `authz-starter` 0.2.0) y la organización sale del contexto abierto. Sin contexto, la llamada falla
  cerrada.

## Scopes de servicio

`MS` dice que quien llama es un servicio; el scope dice cuál puede llamar a cada endpoint. El Gateway manda `X-Service-Scopes: MS,<scope>,...` y el filtro deja `MS` como `ROLE_MS` y cada scope como una authority con su propio nombre, sin prefijo, como el resto de la plataforma. Los scopes que ofrece Accounting son los de su `offers` en el registro de `tpi-system-compose`, y viven en `ServiceScopes`:

| Endpoint | Exige | Quién lo llama |
| --- | --- | --- |
| `POST /courses/{courseId}/challenge-reservations` | `MS` + `accounting.reservation.write` | Motor |
| `POST /courses/{courseId}/chest-rewards` | `MS` + `accounting.reward.write` | Roadmap (backend del cofre) |
| `GET /courses/{courseId}/accounts` (ranking) | `MS` + `accounting.account.read` | Roadmap |
| `GET /life-holds/{lifeHoldId}` | `MS` + `accounting.account.read` | Motor |
| `GET /courses/{courseId}/accounts/{studentId}/challenges/{attemptId}/life-outcome` | `MS` + `accounting.account.read` (o `ADMIN`) | Motor, para reconciliación |
| `GET /courses/{courseId}/accounts/{studentId}/challenges/{attemptId}/economic-outcome` | `MS` + `accounting.account.read` (o `ADMIN`) | Motor, foto económica del intento (vidas, monedas, ítems y cuenta actual). Mismo permiso (`accounting.lives.read` para ADMIN) y mismo flag que `life-outcome` |
| `GET .../accounts/{studentId}/equip-summary` | `MS` + `accounting.account.read` (o `ADMIN`, o `STUDENT`) | Roadmap y Mercado |
| `GET /holds/{holdId}` | `MS` + `accounting.account.read` | Mercado |
| `GET .../accounts/{studentId}/lives-availability` | `MS` + `accounting.account.read` (o `ADMIN`) | Roadmap (Gate) |

`equip-summary` era el único que aceptaba a cualquier servicio, porque Roadmap todavía no tenía `accounting.account.read` en sus `needs` del registro (`tpi-roadmap#139`). Roadmap lo declaró (`tpi-roadmap#139`, cerrada el 2026-10-11, y el `services.yml` de `tpi-system-compose` lo lista en los `needs` de `roadmap-service`), así que ahora lo exige como el resto; un alumno y un `ADMIN` siguen pasando sin scope. **Falta confirmar que la instancia de Roadmap que corre en la mesh lo manda**: sin eso, recibe 403. Mercado ya lo configuró (`tpi-market#139`, mergeada el 2026-10-09, y `tpi-system-compose` 1.26.0), así que `GET /holds/{holdId}` lo exige desde el 2026-10-10 (`tpi-market#126`). Un servicio con `MS` pero sin el scope del endpoint recibe 403.

La lectura `life-outcome` exige además que la organización de la cuenta coincida con la del solicitante. Las pruebas de seguridad usan identidad y scopes simulados: falta verificar que el token efectivo de Motor y el Gateway del entorno entreguen ese scope y la organización correcta.

El resultado de `life-outcome` identifica alumno, cohorte e intento con `student_id`, `course_id` y `attempt_id`, e informa `settlement_status`, `closure_type`, `reversed`, `outcome_version`, `result_revision`, `correlation_id`, `initial_correlation_id`, `initial_life_delta`, `initial_life_reason`, `last_life_delta`, `net_life_delta` y `life_reason`. No incluye `confirmed_at`. Para un snapshot conocido, `correlation_id` es el `event_id` de Motor que estableció su versión; una reentrega idéntica no lo cambia. En históricos `UNKNOWN` puede ser solo la última correlación conocida. `outcome_version` comienza en 1 y aumenta por cada rectificación nueva y reversión confirmadas; es nula si no se conoce el resultado, y no aumenta ante duplicados. `net_life_delta` nulo significa desconocido, no cero. El estado describe lo confirmado por Accounting y no demuestra que Motor no tenga operaciones pendientes.

El filtro ignora cualquier otro header. `tpi-api-gateway#43` (mergeada el 2026-10-08) agregó `X-Session-Id` como header reservado para usuarios: no rompe nada, y Accounting no lo usa.

## Permisos de persona

Cada ruta de persona lleva `@PreAuthorize(AccountingPermissions.PERSON)` (una persona
identificada, nunca un servicio) y `@RequirePermission(permiso, legacyRoles)` del `authz-starter`.
El permiso es del catálogo de `accounting-service` en `tpi-system-compose`, y lo calcula Users. Las
rutas de servicio siguen con los scopes de la tabla de arriba.

`authz.mode` decide cuál de los dos manda:

- `off` (por defecto, `AUTHZ_MODE`): decide el rol de `X-User-Roles`, con la lista `legacyRoles`
  de cada ruta. Es lo que corre hoy.
- `shadow`: decide el rol y deja `authz.shadow.diff` cuando el permiso de Users diría otra cosa.
- `on`: decide el permiso. P1 ya no lo bloquea (resuelta el 2026-11-07): el catálogo separa los
  permisos propios (`*-self.read`, ESTUDIANTE) de los de otro alumno (`accounting.coins.read`,
  `lives.read` e `inventory.read`, solo ADMIN). Las rutas `/{studentId}` de monedas, vidas,
  holds e inventario siguen exigiendo ADMIN en el servicio, como segunda defensa. Antes de
  prenderlo en un ambiente hay que revisar los packs que ya sembró Users (B3 de
  `docs/identity-adoption-notes.md`).

La capa 2 no cambia con el modo: un `/me` saca al alumno de `X-User-Id`, y un PROFESSOR o GESTOR
tiene que estar asignado a la cohorte según Cursos.

| Permiso | Qué permite | Rol con `authz.mode=off` | Rutas |
| --- | --- | --- | --- |
| `accounting.account-self.read` | Estado de la cuenta propia | `STUDENT` | `GET .../accounts/me` |
| `accounting.accounts.read` | Estado de la cuenta de un alumno de las cohortes asignadas | `ADMIN`, `PROFESSOR`, `GESTOR` | `GET .../accounts/{studentId}` |
| `accounting.coins-self.read` | Movimientos y holds de monedas propios; la billetera unida (que además exige `accounting.lives-self.read` y `accounting.inventory-self.read`, controlados en el servicio) | `STUDENT` | `GET .../me/coins-movements`, `GET .../me/coin-holds`, `GET .../me/movements`, `GET .../me/economy-summary` |
| `accounting.coins.read` | Movimientos y holds de monedas de cualquier alumno | `ADMIN` | `GET .../{studentId}/coins-movements`, `GET .../{studentId}/coin-holds` |
| `accounting.lives-self.read` | Movimientos de vidas propios | `STUDENT` | `GET .../me/lives-movements` |
| `accounting.lives.read` | Vidas de cualquier alumno | `ADMIN` | `GET .../{studentId}/lives-movements`, `GET .../{studentId}/lives-availability` (también un servicio con su scope) |
| `accounting.inventory-self.read` | Ítems y movimientos de ítems propios | `STUDENT` | `GET .../me/items`, `GET .../me/items-movements` |
| `accounting.inventory.read` | Ítems, historial y movimientos de ítems de cualquier alumno | `ADMIN` | `GET .../{studentId}/items`, `.../items-history`, `.../items-movements` |
| `accounting.inventory-summary.read` | Resumen de lo equipado | `ADMIN`, `STUDENT` | `GET .../{studentId}/equip-summary` (también un servicio con su scope) |
| `accounting.inventory.write` | Equipar y desequipar lo propio | `STUDENT` | `PUT .../me/items/equipped` |
| `accounting.audit.read` | Auditoría de una cuenta de la organización | `ADMIN` | `GET .../{studentId}/audit-trail` |
| `accounting.reconciliation.read` | Conciliación de una cohorte | `ADMIN` | `GET /courses/{courseId}/coins-reconciliation`, `.../lives-reconciliation` |
| `accounting.cohort-economy.read` | Resumen, evolución y movimientos de una cohorte, y los totales de un alumno de ella | `ADMIN`, `PROFESSOR`, `GESTOR` | `GET /courses/{courseId}/economy/summary`, `/timeline`, `/movements`, `/students/{studentId}/summary` |
| `accounting.coins.grant` | Mover monedas a mano en una cohorte | `ADMIN`, `PROFESSOR` | `POST /courses/{courseId}/coin-grants`, `GET .../coin-grants/policy`, `GET /coin-grants/policy` de la organización (solo ADMIN) y `GET /courses/{courseId}/accounts/balances`. La capa 2 aplica `app.coins.grant.allowed-roles` y exige, según el rol, `TEACHING_WRITE` (rol exacto `PROFESSOR` en la cohorte) o `COHORT_IN_ORGANIZATION` |
| `accounting.economy.read` | Resumen de todas las cohortes de la organización | `ADMIN` | `GET /economy/summary`, `GET /coin-grants/entries` |

`accounting.coins.reverse` está declarado en el catálogo pero no tiene ruta: la reversión directa de
monedas sigue apagada (`app.coins.reversal-handler.enabled=false`), y `ReversalAuthorizationGuard`
impide arrancar con el handler prendido y `authz.mode` distinto de `off`. Un permiso nuevo se
declara primero en Compose y en los paquetes de Users (plan de adopción, sección (g)), y su ruta
suma su fila a `EndpointPermissionMatrixTest`.

| Ruta de `AccountController` | Capa 1 | Capa 2 |
| --- | --- | --- |
| `GET /me` | `STUDENT` | Identidad del alumno y participación confirmada por Cursos |
| `GET /{studentId}` | `ADMIN`, `PROFESSOR` o `GESTOR` | `ADMIN` accede directamente; `PROFESSOR` y `GESTOR` requieren `TEACHING` confirmado por Cursos |
| `GET /` (resumen ranking) | `MS` + `accounting.account.read` (solo servicios, G12-HU14) | El servicio requiere `RANKING_READ` sobre la cohorte, confirmado por Cursos |

Solo `/actuator/health` se expone sin identidad en todos los entornos. Swagger se expone sin identidad en `dev` y en la configuración de tests. Las demás rutas requieren autenticación. Las rutas de consulta de cuentas siguen sujetas a `app.accounts.queries-enabled` y a la disponibilidad de sus adaptadores de Cursos. El perfil `prod` mantiene el flag encendido; `dev` lo deja apagado por defecto para poder arrancar sin credenciales ni una mesh.

La autorización de las consultas de cuentas usa `GatewayCourseAuthorizationAdapter` en todos los perfiles donde `app.accounts.queries-enabled=true`. En `dev`, `DEV_COURSE_AUTHORIZATION=true` habilita las rutas, pero la variable ya no activa un bypass. Si Cursos no responde, Accounting falla cerrado con 503 `DEPENDENCY_UNAVAILABLE`.

Las consultas personales y las de staff no administrador se autorizan primero con una única llamada de servicio a `GET /api/course/course-cohorts/{id}/membership?user_id={actorId}`. Para `/me`, si Cursos confirma `role=STUDENT`, `can_read=true` y la misma cohorte pero la cuenta local no existe, responde 404 `ACCOUNT_NOT_YET_PROVISIONED`: la matrícula existe, pero todavía no hay cuenta visible. Este estado puede persistir si el evento de alta no se publica o no se procesa (por una falla del bus, un consumidor apagado o un evento en DLT), o si se crea una matrícula sin evento; no garantiza que la cuenta aparezca sin intervención. Cursos contesta un solo rol por cohorte y una asignación docente gana a una matrícula `VALIDATED`, así que a quien es alumno y docente en la misma cohorte le contesta el rol docente: si tiene el rol de plataforma de alumno y su cuenta está activa en esa cohorte, `/me` lo autoriza igual (#384). Una pertenencia rechazada o un identificador de cohorte inválido se deniega con 403. Una cohorte inexistente o inactiva, que Cursos responde con 404 y su `type` genérico `resource-not-found` (no tiene uno propio de cohorte), también se deniega con 403, salvo un alumno con su cuenta archivada con el curso (`deletion_reason = COURSE_ARCHIVED`), que conserva la lectura. Si Cursos no responde, devuelve una respuesta incompleta o el Gateway no tiene ruta (404 `route-not-found`, o un 404 con cualquier otro `type`), responde 503 `DEPENDENCY_UNAVAILABLE`.
