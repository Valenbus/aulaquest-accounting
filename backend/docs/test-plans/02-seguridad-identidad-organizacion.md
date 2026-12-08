# 02 — Identidad, autorización y multi-organización

## Alcance

- `GatewayIdentityFilter`: arma el `Authentication` desde `X-Principal-Type`, `X-User-Id`, `X-User-Roles`, `X-Service-Id`, `X-Service-Scopes`, `X-Organization-Id`.
- Capa 1: `@PreAuthorize` + `@RequirePermission` (persona) / `ServiceScopes` (servicio).
- Capa 2: `/me` sale de `X-User-Id`; ALUMNO solo su cuenta; PROFESSOR/GESTOR validados contra Cursos (membership con `user_id`, `can_read=true`, rol docente).
- `OrganizationContext` + `OrganizationContextInterceptor`: persona sin organización → 404 de ruta inexistente, antes del rol. Servicio: `organization_id` en query (opcional, P9).
- `authz.mode` `off` / `shadow` (`authz.shadow.diff`). `on` todavía no se prueba como objetivo: P1 está resuelta (2026-11-07), pero antes hay que revisar los packs de Users de cada ambiente (B3 de `identity-adoption-notes.md`).
- Errores: `ErrorApi` en `application/problem+json`, también 401/403 de la cadena de seguridad.

## Cobertura existente

`EndpointPermissionMatrixTest` (matriz rol↔endpoint), `PermissionAuthorizationMvcTest`, `PermissionShadowModeMvcTest`, tests del filtro, `CallerModeGatewayClientTest`.

## Matriz de identidades para cada endpoint de persona

Para **cada** endpoint de `docs/app_doc/endpoints.md` se generan estos pedidos (test parametrizado, E2E-SVC con MockMvc y stub de Cursos):

| Identidad | Esperado típico |
|---|---|
| Sin headers | 401 `UNAUTHENTICATED` |
| `X-User-Id` no UUID | 401 |
| `X-Principal-Type=robot` | 401 |
| Mezcla de headers de usuario y servicio | 401 |
| Persona válida sin `X-Organization-Id` | 404 `RESOURCE_NOT_FOUND` (antes del rol) |
| Rol que no alcanza | 403 `ACCESS_FORBIDDEN` |
| Rol correcto, otra organización | 404 (cuenta de otra organización = inexistente) |
| Rol correcto, misma organización | 200 |
| Servicio `MS` sin el scope | 403 |
| Servicio `MS` con scope | 200 |

## Casos específicos

| ID | Nivel | Dado | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|---|
| SEC-01 | E2E-SVC | ALUMNO `S1` | `GET /courses/C1/accounts/me` | Devuelve la cuenta de `S1` aunque mande `?studentId=S2` o un body | P0 | ✅ `AccountQueriesEndToEndMySqlIntegrationTest` |
| SEC-02 | E2E-SVC | ALUMNO `S1` | `GET /courses/C1/accounts/S2` | 403 | P0 | ✅ matriz |
| SEC-03 | E2E-SVC | PROFESSOR asignado a `C1` (Cursos `can_read=true`, rol docente) | `GET .../accounts/S2` | 200 | P0 | ✅ `AccountQueriesEndToEndMySqlIntegrationTest` |
| SEC-04 | E2E-SVC | PROFESSOR **no** asignado a `C1` / asignado con `can_read=false` / rol no docente | Idem | 403 | P0 | ✅ `AccountQueriesEndToEndMySqlIntegrationTest` |
| SEC-05 | E2E-SVC | GESTOR con regla global en Cursos pero sin asignación en la cohorte | Idem | 403 (Accounting usa la consulta con `user_id`) | P0 | ✅ `gestorWithoutCohortAssignmentGetsForbiddenEvenWithGlobalRole` (`AccountCourseAuthorizationMvcTest`) |
| SEC-06 | E2E-SVC | GESTOR | Endpoints de monedas/vidas/holds/inventario `/{studentId}` | 403 (GESTOR solo habilita cuenta y economía) | P0 | ✅ `AccountQueriesEndToEndMySqlIntegrationTest` |
| SEC-07 | E2E-SVC | PROFESSOR | `GET .../{studentId}/coins-movements`, `lives-movements`, `coin-holds`, `items` | 403: la ruta exige ADMIN en el servicio (segunda defensa, aunque P1 ya esté resuelta) | P0 | ✅ matriz |
| SEC-08 | E2E-SVC | Cursos caído al autorizar, o con una respuesta inutilizable | PROFESSOR consulta | 503 `DEPENDENCY_UNAVAILABLE` en los dos casos: el adaptador trata la respuesta inutilizable como falla de dependencia, y un error inesperado también falla cerrado | P1 | ✅ `AccountQueriesEndToEndMySqlIntegrationTest` |
| SEC-09 | E2E-SVC | ADMIN de `ORG_A`, cohorte de `ORG_B` | `GET /courses/{C_B}/economy/summary` | 403 (`authorizeCohortStaff`: Cursos no confirma la cohorte para esa organización) | P0 | ✅ `OrganizationIsolationEndToEndMySqlIntegrationTest` |
| SEC-10 | E2E-SVC | Cuenta `S1/C1` en `ORG_B` | ADMIN de `ORG_A` pide `.../S1` | 404 `ACCOUNT_NOT_FOUND`, idéntico a inexistente (sin filtrar existencia) | P0 | ✅ `OrganizationIsolationEndToEndMySqlIntegrationTest` |
| SEC-11 | E2E-SVC | Ranking `GET /courses/C1/accounts` con `organization_id=ORG_A` | Cohorte con cuentas en dos organizaciones (dato forzado) | Solo filas de `ORG_A` | P0 | ✅ `OrganizationIsolationEndToEndMySqlIntegrationTest` |
| SEC-12 | E2E-SVC | Servicio sin `organization_id` en query | Ranking / `holds/{id}` / reserva | 200; métrica `accounting.accounts.organization.assertion{result=absent}` +1 | P1 | ✅ `OrganizationRequirementMvcTest.aServiceMayAssertTheOrganizationAndEachWayIsCounted` |
| SEC-13 | E2E-SVC | Roadmap (`MS`) sin `accounting.account.read` | `GET .../equip-summary` | 403; ADMIN y STUDENT pasan sin scope | P1 | ✅ matriz |
| SEC-14 | E2E-SVC | `GET /holds/{id}` y `/life-holds/{id}` sin scope | — | 403 (desde #205) | P1 | ✅ |
| SEC-15 | E2E-SVC | `authz.mode=shadow`, Users dice "no" para un rol que pasa | Pedido | 200 (decide el rol) + `authz.shadow.diff` registrado | P1 | ✅ `PermissionShadowModeMvcTest` |
| SEC-16 | INT | `app.coins.reversal-handler.enabled=true` y `authz.mode=shadow` | Arranque | Falla (`ReversalAuthorizationGuard`) | P1 | ✅ `ReversalAuthorizationGuardTest` |
| SEC-17 | E2E-SVC | Todo error (400, 401, 403, 404, 409, 500, 503) | — | `Content-Type: application/problem+json`; `type=about:blank`, `title`, `detail`, `instance`, `code`, `params`, `errors`, `request_id` = `X-Request-Id`; 500 sin detalle interno | P1 | ✅ `AccountQueriesEndToEndMySqlIntegrationTest` |
| SEC-18 | E2E-SVC | Flag del controller apagado | Ruta | 404 `RESOURCE_NOT_FOUND` (distinto de `ACCOUNT_NOT_FOUND`) | P2 | ✅ `InventoryQueryFlagOffTest` |
| SEC-19 | INT | `GatewayClient.getForCurrentCaller` con persona | Llamada a Cursos | Reenvía cookie `fu_at`, nunca token de servicio; sin persona usa token de Accounting | P0 | ✅ `CallerModeGatewayClientTest` |
| SEC-20 | E2E-MESH | Gateway real con JWT de alumno | `GET /api/accounting/courses/C1/accounts/me` | 200; sin allowlist → 404 del Gateway | P1 | runbook |

## Notas

- SEC-10/11 son los más importantes: hoy la matriz prueba roles, no organizaciones.
- No probar `authz.mode=on` como comportamiento esperado hasta revisar los packs de Users del ambiente (B3 de `identity-adoption-notes.md`; P1 está resuelta desde el 2026-11-07).
