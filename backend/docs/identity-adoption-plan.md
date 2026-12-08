# Adopción de la base multi-organización de Identidad — `accounting-service` (Tema 08)

> **Estado: aprobado e implementado**, en la PR [#352](https://github.com/2026-P4-BE/tpi-accounting/pull/352) (en draft al 24/10/2026, con los bloqueos que lista su cuerpo). El plan se aprobó en lo general el 21/10 y la fase 2 está completa en la rama; lo que se apartó de este documento está en `docs/identity-adoption-notes.md`. Rama `feature/identity-multiorg-adoption`, creada desde `origin/develop` `84733d3e` (21/10/2026). Fuentes leídas completas: el paquete de Identidad (`LEEME.md`, `skill-integracion-multiorg/SKILL.md` + sus 4 `references/`, `TAREAS.md`, `CONTEXTO.md`, `PAQUETES-BASE.md` y `paquetes-base.yml` en su parte de Accounting, las tres `guias-html/` como texto, `referencias/contrato-v0.md` y lo que cita de Accounting en `joint-agreement.md`, `plan-frente-permisos.md` y `alcance-por-servicio.md`). Código de referencia leído en GitHub: `authz-starter/README.md` de Users #186 (`c62db38e`), `registry/services.yml` de Compose #244, la rama `feature/integration-org-backoffice` de Backoffice y la adopción completa de Theoretical Challenge (PR #116, `feature/HU112-identity-multiorg`). Skill Hub: `contratos-kafka` **v11** (la copia local era v10 y se actualizó con `sync_skills`); no hay skill del Hub para esta adopción (`search_skills` vacío).
>
> Idioma: este documento sigue la convención de `docs/` del repo (español). Código, mensajes de commit y descripción del PR en inglés; el texto que ve el usuario, en español.

## (a) Qué verifiqué y en qué difiere de `TAREAS.md` / `CONTEXTO.md`

`TAREAS.md` es un análisis estático de un `develop` anterior. Contra el `develop` actual (`84733d3e`):

| Afirmación del paquete | Estado real | Efecto en el plan |
|---|---|---|
| Migración `V150__accounting_organization_scope.sql`, "primera libre de la serie compartida" | **No aplica.** Accounting numera con timestamp (`V<yyyyMMddHHmmss>`, skill `migraciones-flyway`) y la última es `V20261020145753`. En prod `spring.flyway.out-of-order=false` (`application-prod.properties:43`): una `V150` es *anterior* a todas las `V2026…` aplicadas y **Flyway no arranca**. Las V106–V113 y V150–V159 de Users no nos afectan (cada servicio tiene su secuencia). | Versión = timestamp del momento del commit, y se renueva si otra migración entra antes del merge. |
| `GET /holds/{id}` y `/life-holds/{id}`: "`STUDENT`/`ADMIN` o M2M" → `accounting.coins.read` / `lives.read` | **Solo M2M**: `ServiceScopes.SERVICE_WITH_ACCOUNT_READ` (`CoinHoldQueryController.java:46`, `LifeHoldQueryController.java:45`). Ninguna persona entra hoy. | Sin permiso de persona. Ponerles uno abriría acceso a STUDENT y ADMIN: sería **agregar privilegios**. |
| `GET .../accounts` (ranking) y `public-detail`: M2M | Correcto, y el ranking además exige rol `MS` en el servicio y `RANKING_READ` confirmado por Cursos (`AccountAuthorizationServiceImpl.java:42-51`). | Sin cambios de permiso; suma filtro por organización. |
| `equip-summary`: `STUDENT`, `ADMIN`; "admite `MS`" | `hasAnyRole('MS', 'ADMIN', 'STUDENT')` (`InventoryQueryController.java:105`), el alumno solo la suya (`InventoryQueryServiceImpl.java:176-177`). `MS` **sin scope**: excepción temporal de CLAUDE.md hasta `tpi-roadmap#139`. | Ruta mixta: rama de servicio por scope o `MS` y rama de persona por permiso (ver tabla de (b)). |
| `accounting.coins.reverse` → ADMIN | **No hay endpoint HTTP de reversión.** La reversión entra por Kafka (`COIN_LEDGER_REVERSAL_REQUESTED`), el handler está **apagado** (`app.coins.reversal-handler.enabled=false`, decisión 2026-10-08, #136), el rol del actor viaja en el payload y `LedgerReversalServiceImpl.java:93` exige `ADMIN`. | Se declara el código (está en el catálogo y en el paquete ADMIN), pero **no queda atado a ningún endpoint**. Pregunta P6. |
| "Usuarios directos autorizan por rol en el controller" | Cierto, pero **la capa 2 también decide por rol**: `AccountAuthorizationServiceImpl.java:53-67` (`STUDENT` para lo propio; `ADMIN` sin consultar a Cursos; `PROFESSOR`/`GESTOR` con Cursos), `InventoryQueryServiceImpl.java:62,72,107,168-177`, `InventoryEquipmentServiceImpl.java:44`. | En `on`, esos chequeos seguirían restringiendo por rol. Se pasan a permiso o a regla de recurso (bloque B3). |
| El catálogo asigna **un** código por entidad a ESTUDIANTE (propio) y a ADMIN (cualquiera) | En `/{studentId}/coins-movements`, `lives-movements` y `coin-holds` el único control es el `@PreAuthorize("hasRole('ADMIN')")`: el servicio no vuelve a mirar (`CoinsHistoryServiceImpl.java:54`, `LivesHistoryServiceImpl.java:53`, `CoinHoldQueryServiceImpl.java:75`). | **Hallazgo grave.** Con `@RequirePermission("accounting.coins.read")` en `on`, un ESTUDIANTE leería el historial de cualquier alumno de su organización. Necesita un permiso que distinga "propio" de "de otro alumno": pregunta P1, propuesta en (c). **Resuelto el 2026-11-07** (B3 de las notas): el catálogo de Compose separa `*-self.read` (ESTUDIANTE) de `coins.read`, `lives.read` e `inventory.read` (solo ADMIN). |
| `X-User-Roles` = `STUDENT`, `PROFESSOR`… | El filtro acepta además `ALUMNO` y `PROFESOR` (`GatewayIdentityFilter.java:34-37,142-147`). El `legacyRoles` del starter compara texto exacto. | `LegacyAuthorization` propio que normaliza igual que el filtro (como hizo Theoretical en `AuthzConfig`). |
| Errores: el starter responde `type: https://tpi.utn.frc/errors/route-not-found` / `access-denied` | CLAUDE.md fija `type: about:blank` en todo `ErrorApi`: "un URI que termine en un slug del Gateway haría que el front cierre la sesión o reintente". | `AuthzProblemFactory` arma el 403 y el 404 con `ErrorApi.of(...)` (`about:blank`, `code`, `request_id`). Pregunta P11, para avisarle a Identidad. |
| "404 idéntico a fila inexistente" | En Accounting, desde el 2026-10-28 una cuenta inexistente **es siempre un 404** en las consultas por alumno: `ACCOUNTING_ACCOUNT_PROVISIONING` en las rutas `/me` y `ACCOUNTING_ACCOUNT_NOT_FOUND` en las `/{studentId}` (antes los historiales, los holds y la auditoría devolvían una página vacía). | La regla real es "**igual que si la cuenta no existiera**", ruta por ruta. Filtrando por organización en el predicado sale sola, porque la fila de otra organización no se encuentra. |
| Tablas a cubrir | Faltan `inventory_item_transitions` (`V20261020145753`, 20/10) y `revoked_orders` (`V20261018170000`). Las dos cuelgan de una cuenta. | Entran en el análisis de herencia. |
| Propagar `organization_id` a 12 tablas | La skill dice lo contrario: "en la tabla que es dueña del dato; los hijos la heredan por su FK. No la dupliques: diverge" (`datos-eventos-migraciones.md` §1.1). Toda tabla hija ya tiene `account_id` con FK a `student_accounts`. | Columna en la raíz y en las tablas técnicas **sin** cuenta padre (ver (b), B1.1). |
| PAR-12: "resolver con Backoffice si es por organización" | La rama de Identidad de Backoffice ya marca los parámetros globales como de plataforma: `ParameterController`/`CourseParameterController` con `@PlatformResource`, `GlobalParameterServiceImpl.update` con `OrganizationContext.requirePlatformContext()`, y `backoffice.parameters.write` tiene scope `platform`. | PAR-12 sigue global y `life_parameters` **no** lleva organización. A confirmar (P4). |
| Envelope Kafka con `organization_id` (7.º campo) | `contratos-kafka` **v11** (ya publicada) sigue exigiendo "exactamente" 6 campos (§2 y checklist §9). Theoretical lo agregó igual y dejó el conflicto anotado como bloqueante. | Pregunta P3; el plan propone campo y header, como el paquete. |
| `contrato-v0.md` §9: "sin migración de datos, se pueden limpiar volúmenes" | Lo contradice `SKILL.md` §4.bis (decisión pendiente). | Se sigue lo que dice el mensaje del equipo: migración en tres pasos, que sirve para los dos escenarios. |
| Courses ancla curso → organización | Su rama `feature/integration-course-org` **no está publicada** (no figura entre las ramas remotas de `tpi-course`). Hoy ningún productor nos manda `organization_id`. | Política de legado (solo TUP, hasta el 2026-12-31) desde el primer día; la organización B queda cerrada en el Gateway. |
| Spring Boot y Jackson | Boot `4.0.0` (`pom.xml:9`), igual que el BOM del starter; Jackson 3 viene con Boot 4. | Compatible. Falta sumar `aspectjweaver`. |
| Token de servicio | Ya existe `services/impl/gateway/ServiceTokenProvider` (un token por `ServiceTarget(audience, scope)`). Mismo nombre simple que la interfaz del starter, en otro paquete. | Adaptador `AuthzServiceTokenProvider` → `tokenFor(new ServiceTarget("users-service", "users.authz.read"))`. |

Se mantiene sin cambios: `GatewayIdentityFilter` sigue armando el `Authentication`, el MS sigue siendo exclusivo de servicios, `GESTOR` lee cuentas solo con membership docente confirmada por Cursos, las reglas `/me` (`studentId` desde `X-User-Id`) y la de equipar.

## (b) Cambios priorizados

Orden de implementación (fase 2, un commit por paso): **B1 → B2 → B3 (`off` → `shadow` → `on`) → B4 → tests → docs**. Ninguna organización distinta de TUP se habilita en el Gateway hasta que pase la matriz A↔B.

### B1. Aislamiento por organización (datos y consultas)

**B1.1 Migración `V<timestamp>__organization_scope.sql`** (un archivo, tres secciones en orden; en MySQL cada DDL hace commit implícito, así que un fallo a mitad se corrige con una migración nueva, nunca editando esta):

1. `ADD COLUMN organization_id CHAR(36) NULL`. Tablas:
   - **Raíz:** `student_accounts`.
   - **Técnicas sin cuenta padre:** `outbox_events`, `processed_events`, `cohort_archive_jobs`.
   - **Auditoría:** `audit_entries` (su `account_id` es nullable y sin FK).
   - **Espejos `_audit`** de cada una.
2. `UPDATE … SET organization_id = '00000000-0000-4000-8000-000000000001' WHERE organization_id IS NULL` (en una base vacía no hace nada). En `audit_entries`, solo las filas que tienen `account_id`; el resto queda `NULL` (P5).
3. `MODIFY … NOT NULL`, **sin `DEFAULT`** en ningún momento (salvo `audit_entries`, ver P5). Después:
   - `student_accounts`: índices `(organization_id, course_cohort_id)` para el ranking, el archivado y la conciliación por curso, y `(organization_id, student_id)`.
   - `processed_events`: PK `(organization_id, event_id)`. Así el mismo `event_id` en A y en B son dos procesamientos (pide la skill) y `registerIfAbsent` sigue siendo un `INSERT … ON DUPLICATE KEY UPDATE` sobre esa PK.
   - `cohort_archive_jobs`: la unicidad pasa a `(organization_id, course_cohort_id)`.
   - **Unicidades que siguen globales**, con el motivo en el comentario de la migración: `uq_student_accounts_enrollment` y `uq_student_accounts_student_course`. `student_id` (cuenta de Users), `enrollment_id` y `course_cohort_id` son UUID globales (una persona en dos organizaciones son dos cuentas). Prefijar la organización no cambia el resultado y debilitaría el `UNIQUE` del modelo.
   - `outbox_events.event_id` sigue único global (lo genera Accounting).
   - **Triggers:** los de auditoría (`V10`) listan las columnas una por una, así que hay que recrear los `_ai`/`_au` de cada tabla tocada (requisito de prod: `SUPER` o `log_bin_trust_function_creators`, ya documentado en CLAUDE.md).
   - **Hijas que heredan por `account_id`** (sin columna): `coins_ledgers`, `lives_ledgers`, `coin_holds`, `life_holds`, `inventory_items`, `inventory_item_transitions`, `challenge_settlements`, `revoked_orders`. No se tocan los ledgers: siguen inmutables y no hace falta ningún `UPDATE` sobre ellos.
   - **Sin organización:** `life_parameters` (PAR-12 global, P4).
   - Esquemas H2 de test (`src/main/resources/db/*/h2`, `src/test/resources/db/*/h2`) actualizados igual.
   - Se prueba sobre una base vacía (obligatorio) y como upgrade sobre el esquema anterior con filas sembradas, con conteos antes y después (todas en TUP). `SchemaConformanceTest` y `check-migrations.sh`.

**B1.2 Entidades:** `organizationId` (`String`/UUID, `nullable = false`, `updatable = false`) en `StudentAccountEntity`, `OutboxEventEntity`, `ProcessedEventEntity` (id compuesto), `CohortArchiveJobEntity` y `audit_entries` (JDBC, `JdbcAuditEntryStore`). Al crear se fija solo desde el envelope validado (alta por `STUDENT_ENROLLED`) o desde la cuenta padre; nunca desde el cuerpo de un pedido.

**B1.3 Repositorios: el filtro va en el predicado, antes de paginar o contar.**
- `AccountKey` suma `organizationId`; `lockByKey`, `findByKey`, `findAccountIdByKey` y las proyecciones de ranking filtran por `(organization_id, student_id, course_cohort_id)` (`JpaStudentAccountRepository.java:30-52,119-160`).
- Historiales de monedas y vidas, holds de la cuenta, inventario e `items-history`: hoy resuelven primero el `account_id` por clave, así que al resolverlo con la organización ya quedan acotados. Se revisa cada consulta que entra por otro camino: `JpaCoinsLedgerRepository.java:72-143`, `JpaLivesLedgerRepository.java:73-115`, `findByCatalogItemId` (se borró en la #490, sin uso), holds por `(courseId, orderId)`.
- Búsquedas por id sin alumno (`GET /holds/{holdId}`, `GET /life-holds/{id}`, `releaseHoldsByOrder`): join a la cuenta y se devuelve su organización para el guard M2M.
- Auditoría (`JdbcAuditEntryReader.java:61-95`): por cuenta ya acotada.
- Jobs globales (vencimiento de coin holds, conciliaciones, relay, limpieza, recuperación de archivados): siguen recorriendo todo, pero **cada unidad lleva la organización de su fila** para el log, el outbox y el evento. No mezclan montos entre organizaciones: ya no mezclaban entre cursos.

**B1.4 Respuesta idéntica:** una cuenta de otra organización responde **lo mismo que una cuenta inexistente en esa ruta**. Es `ACCOUNTING_ACCOUNT_NOT_FOUND`, `ACCOUNTING_ACCOUNT_PROVISIONING` o `ROUTE_NOT_FOUND`, según la ruta: desde el 2026-10-28 ninguna consulta por alumno responde página vacía para una cuenta que no existe (`docs/app_doc/endpoints.md`, "Alumno sin cuenta"). Sale del mismo `ErrorApi.of(...)` o de la misma rama del servicio. Un test compara las dos respuestas completas para la misma URL y el mismo `X-Request-Id`.

### B2. Contexto de organización

- `GatewayIdentityFilter` lee `X-Organization-Id` (UUID canónico; si es inválido, se trata como ausente) y lo guarda en el principal de persona. **No suma reglas de rechazo** a las que ya tiene (el 401 sigue siendo solo para un juego de headers incoherente).
- **Rutas de persona** sin organización (cuenta de plataforma, header ausente o malformado) → el 404 genérico (`ROUTE_NOT_FOUND`), **nunca TUP**. Las cuentas de plataforma no tienen acceso en esta entrega: los grants de soporte quedan fuera.
- **Rutas M2M:** el token no trae organización, así que sale de la **fila** (cuenta, hold o life hold). Se acepta un `organization_id` opcional en query, como hace Courses: si viene y no coincide con la fila, el mismo 404 o página vacía. La reserva de desafío toma la organización de la cuenta.
- **Guard:** se usa `ResourceOrgGuard` del starter (`require`, `queryOrganization`) donde encaja, con un `AuthzProblemFactory` que delega en el mismo `ErrorApi.of` que el handler de "no encontrado". Como Accounting resuelve casi todo por clave (la fila de otra organización ni se carga), el guard explícito queda para las búsquedas por id (holds) y como red de seguridad.
- **Llamadas salientes:** la consulta de membership a Cursos (`GatewayCourseAuthorizationAdapter.java:31`) **ya suma** `organization_id`, tomado de `OrganizationContext` (commit `e45c105e`), en las tres llamadas: membresía, cohorte y PAR-12. El `develop` de Cursos todavía ignora el parámetro, así que no cambia nada hasta que lo lea (dependencia D1). El camino viejo de PAR-12 contra Backoffice, hoy apagado por flag, sigue sin organización (P4). Accounting no reenvía nunca un `X-Organization-Id` recibido de un cliente: el Gateway lo reinyecta.

### B3. Autorización por permiso con `authz-starter`

- `pom.xml`: `ar.edu.utn.frc.tup.p4:authz-starter:0.1.0-SNAPSHOT` + `org.aspectj:aspectjweaver`. Propiedades:
  - `authz.mode=${AUTHZ_MODE:off}`
  - `authz.users-base-url=${USERS_AUTHZ_BASE_URL:}`
  - `authz.cache.ttl=${AUTHZ_CACHE_TTL:PT60S}`
  - `authz.cache.stale-grace=${AUTHZ_CACHE_STALE_GRACE:PT5M}`
  - `authz.catalog-path` (opcional hasta que Compose monte el `permissions.json`)
  - `authz.kafka.enabled=${AUTHZ_KAFKA_ENABLED:false}`
  - `authz.kafka.group-id=${spring.application.name}-authz-${INSTANCE_ID:local}`
  
  Sin secretos en el repo.
- **Beans (`AuthzConfig`):**
  - `ServiceTokenProvider`: adapta el nuestro (audiencia `users-service`, scope `users.authz.read`).
  - `LegacyAuthorization`: normaliza `ALUMNO`/`PROFESOR` como el filtro.
  - `AuthzProblemFactory`: 403/404 con `ErrorApi.of`, `about:blank`, `code`.
- Cada `@PreAuthorize` de rol de persona se reemplaza por `@PreAuthorize(PERSON)` (persona autenticada, nunca `MS`; mantiene la regla "todo endpoint tiene `@PreAuthorize`" de `EndpointPermissionMatrixTest`) **+** `@RequirePermission(código, legacyRoles = {…})`. Las rutas M2M conservan `ServiceScopes.*` sin cambios.
- **Capa 2:** los chequeos de rol del servicio pasan a permiso o a regla de recurso, conservando el resultado de hoy:
  - lo propio = `X-User-Id` coincide;
  - el PROFESOR/GESTOR, contra Cursos como hasta ahora;
  - la lectura de otra cuenta sin Cursos, con el permiso de P1 (hoy es el bypass de ADMIN en `AccountAuthorizationServiceImpl.java:59`).
- **Secuencia:**
  1. `off`: decide el rol y el guard ya corre.
  2. `shadow`: decide el rol y se revisa cada `authz.shadow.diff` con la matriz.
  3. `on` en TUP: el default de prod pasa a `on`; dev y test quedan en `off`.

  La tabla rol→permiso va en el PR como evidencia.

**Tabla endpoint → rol actual → permiso** (bajo `${app.api.private-path}`; los códigos son los del catálogo, salvo `accounting.accounts.inspect`, que se propuso en P1 y quedó descartado el 2026-11-07: con el catálogo actual las rutas `/{s}` usan el código de ADMIN y mantienen la guarda de ADMIN en el servicio; las columnas que lo nombran quedan como registro de la propuesta):

| Endpoint | Hoy (archivo:línea) | Permiso | `legacyRoles` | Regla de recurso que se conserva |
|---|---|---|---|---|
| GET `/courses/{c}/accounts/me` | `STUDENT` (`AccountController.java:37`) | `accounting.accounts.read` | STUDENT | `X-User-Id` + Cursos `PARTICIPANT_READ` |
| GET `/courses/{c}/accounts/{s}` | `ADMIN`, `PROFESSOR`, `GESTOR` (`:44`) | `accounting.accounts.read` | ADMIN, PROFESSOR, GESTOR | sin `inspect`: Cursos `TEACHING`; con `inspect` (hoy ADMIN): sin Cursos |
| GET `/courses/{c}/accounts`, `/{s}/public-detail` | M2M `accounting.account.read` (`:52,:61`) | — | — | scope + organización de la fila |
| GET `/me/coins-movements` | `STUDENT` (`CoinsHistoryController.java:52`) | `accounting.coins.read` | STUDENT | propio |
| GET `/{s}/coins-movements` | `ADMIN` (`:80`) | `accounting.coins.read` **y** `accounting.accounts.inspect` (P1) | ADMIN | — |
| GET `/me/lives-movements` | `STUDENT` (`LivesHistoryController.java:52`) | `accounting.lives.read` | STUDENT | propio |
| GET `/{s}/lives-movements` | `ADMIN` (`:80`) | `accounting.lives.read` **y** `accounting.accounts.inspect` | ADMIN | — |
| GET `/{s}/lives-availability` | M2M read o `ADMIN` (`LivesAvailabilityController.java:42`) | rama persona: `accounting.lives.read` **y** `inspect`; rama servicio: scope | ADMIN | — |
| GET `/me/coin-holds` | `STUDENT` (`CoinHoldAccountController.java:45`) | `accounting.coins.read` | STUDENT | propio |
| GET `/{s}/coin-holds` | `ADMIN` (`:62`) | `accounting.coins.read` **y** `inspect` | ADMIN | — |
| POST `/courses/{c}/coin-grants`, GET `.../coin-grants/policy` | `ADMIN`, `PROFESSOR` (`CoinGrantController`) | `accounting.coins.grant` | ADMIN, PROFESOR | cohorte (capa 2) |
| GET `/holds/{id}`, `/life-holds/{id}` | M2M read (`CoinHoldQueryController.java:46`, `LifeHoldQueryController.java:45`) | — | — | scope + organización de la fila |
| GET `/me/items` | `STUDENT` (`InventoryQueryController.java:53`) | `accounting.inventory.read` | STUDENT | propio |
| GET `/{s}/items`, `/{s}/items-history` | `ADMIN` (`:68,:85`) | `accounting.inventory.read` **y** `inspect` | ADMIN | — |
| GET `/me/items-movements` | `STUDENT` (`ItemMovementsController.java`) | `accounting.inventory-self.read` | STUDENT | propio |
| GET `/{s}/items-movements` | `ADMIN` (`ItemMovementsController.java`) | `accounting.inventory.read` **y** `inspect` | ADMIN | — |
| GET `/{s}/equip-summary` | `MS`, `ADMIN`, `STUDENT` (`:105`) | rama persona: `accounting.inventory.read` (propio) o + `inspect` (de otro); rama servicio: `MS` (excepción `tpi-roadmap#139`) | ADMIN, STUDENT | propio si no tiene `inspect` |
| PUT `/me/items/equipped` | `STUDENT` (`InventoryEquipmentController.java:43`) | `accounting.inventory.write` | STUDENT | propio |
| GET `/{s}/audit-trail` | `ADMIN` (`AuditTrailController.java:52`) | `accounting.audit.read` | ADMIN | — |
| GET `/courses/{c}/coins-reconciliation`, `/lives-reconciliation` | `ADMIN` (`CoinsReconciliationController.java:42`, `LivesReconciliationController.java:43`) | `accounting.reconciliation.read` | ADMIN | filtro por organización |
| POST `/courses/{c}/challenge-reservations` | M2M `accounting.reservation.write` (`ChallengeReservationController.java:59`) | — | — | scope + organización de la cuenta |
| GET `/public/ping` | público | — | — | — |

Contra `paquetes-base.yml`:
- ESTUDIANTE: `accounts.read`, `coins.read`, `lives.read`, `inventory.read`, `inventory.write` (5).
- PROFESOR y GESTOR: `accounts.read` (1).
- ADMIN: 7 (`inspect` se descartó con P1, 2026-11-07).

Un **bug actual no se convierte en permiso**: no encontré ninguno, pero `equip-summary` con `MS` sin scope queda como excepción temporal, no como permiso.

### B4. Eventos con `organization_id`

- **Producción:** `outbox_events.organization_id` se escribe con la organización de la cuenta en la misma transacción (`recordEntry`, holds, liquidaciones, respuestas a comandos). El relay la pone en el envelope (`organization_id`, al final; desde el 2026-10-22 sin esperar P3, porque Motor la lee solo del sobre, #351) **y** en el header Kafka `organization_id`, y la conserva en el reenvío (`OutboxEventPort.resend`). `traceparent` sigue en header. `event_version` sigue en 1. El AsyncAPI se actualiza en el mismo PR.
- **Consumo** (`InboundEventDispatcher`, `CoursesEventsListener`, `AdministrationEventsListener`), **antes de `registerIfAbsent`**:
  1. Si el envelope y el header traen organización distinta → DLT, sin efecto.
  2. Se compara con la fila local: la cuenta (`studentId + courseId`), el hold o el job. Si difiere → DLT, sin efecto.
  3. `STUDENT_ENROLLED` sin cuenta previa: la organización **es** la del envelope de Courses, que es el ancla. Con la cuenta ya existente en otra organización → DLT.
  4. Sin campo: `LegacyOrganizationPolicy` aislada (flag `app.messaging.legacy-organization.enabled=true`, retiro `2026-12-31`) que acepta **solo** si la fila es TUP o, en un alta, la crea en TUP. **Diferencia con lo implementado:** la política se borró el 2026-10-28 (`0cab2510`), antes del retiro previsto, y el contador nunca se construyó. Hoy un mensaje sin campo ya es mal formado y va al DLT (ver `docs/identity-adoption-notes.md`).
  5. Recién ahí: idempotencia por `(organization_id, event_id)` y efecto.
- Un mensaje con la organización rota es "mal formado" según CLAUDE.md (DLT sin reintentos). Un cierre de Motor con la organización de otra cuenta **no** va a `LIQUIDATION_REJECTED`: sería avisar a quien no corresponde (P8).
- `administration.events` (PAR-12): sin cambio si es global.
- `users.events` (`ORGANIZATION_SUSPENDED`, `PERMISSIONS_CHANGED`): fuera de esta entrega. La invalidación del starter queda cableada y apagada; los jobs siguen recorriendo cuentas de una organización suspendida, pero el HTTP ya lo corta el Gateway. Se anota en las notas.

### Fuera de esta entrega (a `docs/identity-adoption-notes.md`)
Grants de soporte para cuentas de plataforma, consumo de `ORGANIZATION_*`, campos `authz.decision` en el log (Log4j2 y los key-values de SLF4J 2: hay que verificar el layout), `authz.catalog-path` hasta que Compose monte el catálogo y actualización de CLAUDE.md, `docs/account-security.md` y `docs/architecture-rules.md` (la "capa 1" deja de ser `hasRole`).

## (c) Permisos que Accounting declara en Compose (`registry/services.yml`, PR a `tpi-system-compose`)

Ninguno coincide con un scope M2M (`accounting.account.read` en singular es scope; `accounting.accounts.read` en plural es permiso, y el paquete ya marca esa cercanía), así que ninguno queda esperando la excepción de #244.

```yaml
  accounting-service:
    segment: accounting
    port: 8090
    team: accounting
    database: mysql
    offers:
    - accounting.account.read
    - accounting.reservation.write
    needs:
    - course.enrollment.read
    - backoffice.parameters.read
    - users.authz.read                 # nuevo
    permissions:
    - code: accounting.accounts.read
      scope: organization
      label: "Cuentas: ver"
      label_en: "Accounts: view"
      description: "Consultar estado y saldo de cuentas dentro de los cursos permitidos"
      description_en: "View account status and balances within permitted courses"
    - code: accounting.coins.read
      scope: organization
      label: "Monedas: ver movimientos"
      label_en: "Coins: view movements"
      description: "Consultar movimientos y reservas de monedas de la cuenta propia o de una cuenta autorizada"
      description_en: "View coin movements and holds of the caller's account or an authorized account"
    - code: accounting.coins.reverse
      scope: organization
      label: "Monedas: revertir movimiento"
      label_en: "Coins: reverse movement"
      description: "Revertir un movimiento como operación administrativa atribuida y auditada"
      description_en: "Reverse a movement as an attributed, audited administrative action"
      reason: "Solo ADMIN revierte; leer y revertir son acciones distintas sobre el ledger"
    - code: accounting.lives.read
      scope: organization
      label: "Vidas: ver movimientos"
      label_en: "Lives: view movements"
      description: "Consultar disponibilidad, movimientos y reservas de vidas"
      description_en: "View life availability, movements and reservations"
    - code: accounting.inventory.read
      scope: organization
      label: "Inventario: ver"
      label_en: "Inventory: view"
      description: "Consultar el inventario propio o el de una cuenta autorizada"
      description_en: "View the caller's inventory or an authorized account's inventory"
    - code: accounting.inventory.write
      scope: organization
      label: "Inventario: equipar"
      label_en: "Inventory: equip"
      description: "Cambiar el equipamiento de la cuenta propia"
      description_en: "Change the equipment of the caller's own account"
    - code: accounting.audit.read
      scope: organization
      label: "Auditoría: ver"
      label_en: "Audit: view"
      description: "Consultar el historial de auditoría de una cuenta de la organización"
      description_en: "View the audit history of an organization account"
    - code: accounting.reconciliation.read
      scope: organization
      label: "Conciliación: ver"
      label_en: "Reconciliation: view"
      description: "Consultar los resultados de conciliación de un curso de la organización"
      description_en: "View reconciliation results for a course of the organization"
    # PROPUESTO (P1) y DESCARTADO el 2026-11-07 (B3 de las notas): no se pide a Compose.
    - code: accounting.accounts.inspect
      scope: organization
      label: "Cuentas: inspeccionar cualquier cuenta"
      label_en: "Accounts: inspect any account"
      description: "Ver monedas, vidas, reservas e inventario de cualquier alumno de la organización, sin ser su docente"
      description_en: "View coins, lives, holds and inventory of any student of the organization without teaching them"
      reason: "ESTUDIANTE lee solo lo propio y ADMIN lee cualquier cuenta: dos roles, acciones distintas sobre la misma entidad"
```

`reason` va en `coins.reverse` e `inspect` porque son terceras acciones (regla del renderer). `accounting.accounts.inspect` **no está en el catálogo propuesto**: se documentó acá y en las notas mientras P1 estaba abierta. **Resuelto el 2026-11-07** (B3 de las notas): no hace falta, porque el catálogo ya separa propio y ajeno. Asignación a paquetes: la de `paquetes-base.yml`, más `inspect` solo en ADMIN.

## (d) Riesgos, dependencias y orden

**Dependencias con otros equipos**

| # | Con quién | Qué hace falta | Mientras tanto |
|---|---|---|---|
| D1 | **Courses** (ancla curso → organización) | `organization_id` en el envelope y el header de `courses.events` (`STUDENT_ENROLLED`, `STUDENT_UNENROLLED`, `COURSE_COHORT_ARCHIVED`). Al 24/10 está en tpi-course#202, todavía en draft, que agrega el scope y `organization_id` en `STUDENT_ENROLLED`; su `develop` no tiene organizaciones. Y saber si la membership con `user_id` exige `organization_id` en query para servicios. | Legado solo-TUP. Sin esto no se puede dar de alta una cuenta de B. |
| D2 | **Identidad** | Publicar el `authz-starter` (GitHub Packages); hasta entonces el PR queda en draft y la CI no resuelve la dependencia. Merge de Users #186, Gateway #68 y Compose #244. | Instalación local desde `tpi-users`. |
| D3 | **Compose** | PR con el bloque de (c), `needs: users.authz.read`, render y `ci-verify.sh`; sembrar el cliente (`seed-service-client-v2.sh --team accounting accounting-service users.authz.read`). | Sin `USERS_AUTHZ_BASE_URL`, `shadow`/`on` no arrancan: dev queda en `off`. |
| D4 | **Motor, Mercado, Roadmap** | Mandar `organization_id` en `challenges.events`, `market.events` y en los comandos de `accounting.events`; opcionalmente afirmarla en las llamadas M2M. | Legado solo-TUP. |
| D5 | **Notifications** (dueño de `contratos-kafka`) | Revisión del sobre (7.º campo) — P3. | — |
| D6 | **Backoffice** | Confirmar PAR-12 global — P4. | Global. |
| D7 | **Front** | El 403 y el 404 conservan `code`; el 403 por permiso sale con el `code` de hoy (`FORBIDDEN`). | — |

**Riesgos**

- **R1** (alto): el hallazgo de P1. Pasar a `on` sin resolverlo deja que un alumno lea las cuentas de otros. Mitigación: no pasar a `on` sin P1 cerrada; el test de matriz incluye un ESTUDIANTE contra cada ruta `/{studentId}`. **Resuelta el 2026-11-07:** ver B3 de `identity-adoption-notes.md`.
- **R2**: la migración recrea triggers en prod (privilegio `SUPER`/`log_bin_trust_function_creators`) y no tiene vuelta atrás. Se prueba sobre una base vacía y como upgrade.
- **R3**: el envelope de 7 campos rompe la letra de `contratos-kafka` v11. Los consumidores que ignoran campos desconocidos siguen andando; los nuestros validan el sobre a mano (`EnvelopeContract`) y hay que dejarlos aceptar el campo nuevo.
- **R4**: el starter hace su propio HTTP a Users y escribe el MDC en el listener de invalidación. Las reglas de ArchUnit ("HTTP solo en el adaptador del Gateway", "MDC solo por los helpers") miran nuestro bytecode, no el de la librería. Igual se documenta la excepción en `docs/architecture-rules.md`.
- **R5**: si los jobs no filtran por organización suspendida, siguen moviendo holds de B, por ejemplo al vencerlos. Es aceptado mientras B esté cerrada.
- **R6**: el modo `on` depende de Users. Con Users caído más de TTL + gracia, todas las rutas de persona responden 403, y las M2M no. Las sensibles (`sensitive = true`) no existen hoy por HTTP.

**Orden:** respuestas de Identidad a P1, P3 y P11 → B1 (migración y repositorios) → B2 (contexto y guard) → B3 en `off`, después `shadow` con la matriz → B4 → tests A↔B → `on` en TUP con el starter publicado y los packs de Users revisados (P1 se cerró el 2026-11-07, B3 de las notas) → PR a Compose → abrir B en el Gateway cuando Courses publique `organization_id`.

## (e) Estimación

| Bloque | Días-persona |
|---|---:|
| B1: migración (tres pasos, triggers, espejos, H2), entidades, repositorios, respuesta idéntica | 3–4 |
| B2: contexto en el filtro, guard, rutas M2M con organización de la fila, llamada a Cursos | 2–3 |
| B3: starter, `AuthzConfig`, 18 rutas anotadas, capa 2 de rol → permiso, `shadow` y `on` | 3–4 |
| B4: outbox + relay + header, validación previa a la idempotencia en los 3 listeners, política de legado, AsyncAPI | 3–4 |
| Tests (matriz rol × endpoint en `on`, ALLOW/DENY sueltos, `shadow`, A↔B por endpoint, listados, eventos cruzados, migración vacía y upgrade) y docs | 3 |
| **Total** | **14–18** |

Coincide con el 13–18 de `TAREAS.md`. Lo que suma (capa 2 por rol, triggers explícitos) se compensa con no propagar la columna a ocho tablas hijas.

## (f) Preguntas abiertas para Identidad

1. **P1 — Propio vs. de otro alumno (resuelta el 2026-11-07, ver B3 de `identity-adoption-notes.md`; ya no bloquea `on`).** `accounting.coins.read`, `lives.read` e `inventory.read` cubren a la vez `/me` (ESTUDIANTE) y `/{studentId}` (hoy solo ADMIN), y en monedas y vidas el servicio no vuelve a controlar. Opciones:
   - **(A, recomendada)** un código más, `accounting.accounts.inspect`, solo para ADMIN, que exigen las rutas `/{studentId}` y que reemplaza el bypass de Cursos del ADMIN en `GET /accounts/{studentId}`;
   - (B) un código `.read` de "cualquier cuenta" por entidad (tres más);
   - (C) conservar en la capa 2 la distinción por rol mientras tanto (el modo `on` quedaría con rol en esas rutas).
   
   ¿Cuál aceptan?
2. **P2 — ADMIN sin docencia.** Hoy un ADMIN lee `/accounts/{studentId}` de cualquier curso sin consultar a Cursos. Con un solo `accounts.read` compartido con PROFESOR/GESTOR, ¿confirman que eso se expresa con el permiso de P1 y no con el rol?
3. **P3 — Sobre de 7 campos.** `contratos-kafka` v11 exige exactamente 6. ¿Quién propone la revisión a Notifications? ¿Alcanza con el header `organization_id` mientras tanto?
4. **P4 — PAR-12.** La rama de Backoffice lo trata como parámetro de plataforma (`@PlatformResource`, `requirePlatformContext`). ¿Confirman que queda global y que `life_parameters` no lleva organización?
5. **P5 — Filas sin organización.** Las líneas de `audit_entries` sin cuenta (jobs, arranque, PAR-12) no tienen organización. ¿Aceptan `NULL` = "sistema/plataforma", como hace Users con las cuentas de plataforma, o prefieren excluir esas líneas del almacén?
6. **P6 — `accounting.coins.reverse`.** No hay endpoint: la reversión es un comando Kafka apagado, con el rol en el payload. ¿El permiso lo valida el servicio que encola (Backoffice) con `X-Delegated-User`/actor firmado, o Accounting tiene que revalidar con Users al ejecutar (`sensitive`, D-P7)? ¿Lo declaramos igual sin endpoint?
7. **P7 — Courses.** ¿Fecha y forma del `organization_id` en `courses.events`? ¿La membership `GET /course-cohorts/{id}/membership?user_id=` exigirá `organization_id` en query para servicios?
8. **P8 — Cierre de Motor con organización ajena.** ¿Va al DLT (nadie se entera) o se rechaza con `LIQUIDATION_REJECTED` a Motor (que tendría que leer la organización)? Proponemos DLT.
9. **P9 — Afirmación M2M.** ¿Motor, Mercado y Roadmap van a mandar `organization_id` en query? ¿Es obligatoria en algún momento o queda opcional?
10. **P10 — Starter.** ¿Fecha de publicación (GitHub Packages) y si va a seguir anclado a Boot 4.0.0? ¿El `authz.decision` con key-values de SLF4J 2 está probado con Log4j2?
11. **P11 — `type` de los problemas.** Nuestro contrato fija `type: about:blank` (un slug del Gateway dispara cierre de sesión o reintento en el front). ¿Aceptan que el 403/404 de Accounting siga con `about:blank` y `code`, igual que el resto de nuestros errores?
12. **P12 — Datos existentes.** ¿Para cuándo la decisión "conservar con TUP" o "arrancar de cero"? La migración sirve para las dos, pero el retiro de la política de legado depende de eso.
13. **P13 — Soporte.** ¿Hace falta en esta entrega el acceso de una cuenta de plataforma con grant (`platform.support.access`)? Hoy recibiría 404 en toda ruta de persona.

**Quién decide cada una.** Dependen de otros equipos: P1 y P2 (el catálogo y los paquetes son de Identidad), P3 (Notifications), P4 (Backoffice), P7 (Courses), P10 y P12 (Identidad). P1 se cerró el 2026-11-07 (B3 de las notas), sin necesitar la opción C.

**Decididas por Accounting (21/10/2026)**, se le avisan a Identidad:

| # | Decisión | Revisión pendiente |
|---|---|---|
| P5 | `audit_entries.organization_id` nullable: `NULL` = sistema/plataforma. Una línea con `account_id` siempre lleva la organización de su cuenta (lo controla un test). | — |
| P6 | `accounting.coins.reverse` se declara en Compose y en el paquete ADMIN, sin endpoint. El handler sigue apagado. El arranque **falla** si `app.coins.reversal-handler.enabled=true` y `authz.mode` no es `off`, porque hoy la regla "solo ADMIN" lee el rol del payload (ver abajo). | Al prender el handler: los cambios de la lista de abajo. |
| P8 | Un cierre de Motor (o cualquier mensaje) cuya organización no coincide con la de la cuenta va al DLT sin reintentos, con WARN sin ids de la otra organización y la métrica `result`. Nunca un `LIQUIDATION_REJECTED`. | — |
| P9 | `organization_id` en query **opcional** en las rutas M2M: si viene y no coincide con la fila, la respuesta es la misma que con el recurso inexistente; si no viene, manda la fila. | **Sí, obligatoria.** Pasa a requerida (sin ella, la misma respuesta de recurso inexistente) cuando Motor, Mercado y Roadmap la manden, en un cambio aparte. Disparador: cada equipo confirma que la manda. Hasta entonces se cuenta con la métrica `accounting.accounts.organization.assertion` (tag `result`: `present`/`absent`/`invalid`, `OrganizationAssertionMetrics`), para ver quién falta. Queda en `docs/identity-adoption-notes.md` y en Pendientes de CLAUDE.md. |
| P11 | El 403 y el 404 de Accounting salen con `type: about:blank`, `ErrorApi.of(...)` y el `code` de siempre. | — |
| P13 | Sin acceso de soporte en esta entrega: una cuenta de plataforma recibe la respuesta de recurso inexistente. | Cuando Users ofrezca `users.support-grants.read` en Compose. |

**P6, si el handler de reversión se prende.** Hoy el actor y su rol vienen en el payload del comando (`CoinReversalRequestHandlerImpl.parseActorRole`, `LedgerReversalServiceImpl.requireAuthorizedActor`, `:93`) y Kafka no tiene ACL (D-O5), así que cualquier productor puede decir "soy ADMIN". Eso es aceptable solo con el canal apagado. Prenderlo exige, antes:

1. Validar el permiso del actor contra Users al ejecutar: `accounting.coins.reverse`, sensible, sin la gracia de caché (D-P7). El HTTP no sirve acá (no hay request); se usa el camino de actor delegado del starter (`requireDelegatedActor` con un `CallerContext.service`), **a verificar** que funcione fuera de un request.
2. Que la organización del actor (la respuesta de Users) sea la de la cuenta revertida. Si no, rechazo con la misma forma que una cuenta inexistente.
3. Que el sobre traiga la organización de la cuenta (B4).
4. Definir qué pasa con Users caído: D-P7 dice denegar y no reintentar. Sería un motivo de rechazo nuevo en `COIN_LEDGER_REVERSAL_REJECTED`, que es un cambio de contrato y va al AsyncAPI.
5. Que la auditoría registre el permiso evaluado, no el rol del payload.
6. Acordar quién produce el comando y validar el `producer` esperado.

No se implementa en esta entrega (CLAUDE.md: apagado hasta que haya un requisito del PRD).

## (g) Cómo sigue creciendo el servicio después de la adopción

La adopción no es un cambio único: deja una regla para cada feature nueva. Se documenta en `docs/account-security.md`, en CLAUDE.md y en la skill `nuevo-endpoint` en el mismo PR.

**Entidad o tabla nueva**
- Si cuelga de una cuenta (`account_id` con FK), hereda la organización: no lleva columna y se consulta por la cuenta, ya acotada.
- Si es una raíz o una tabla técnica sin cuenta padre, nace con `organization_id CHAR(36) NOT NULL` sin `DEFAULT` en su propia migración, y su repositorio filtra por organización en el predicado. Lo controla un test de esquema nuevo (`SchemaConformanceTest` suma la regla: toda tabla de negocio tiene `organization_id` o una FK a `student_accounts`, salvo una lista explícita como `life_parameters`).

**Endpoint de persona nuevo**
1. Buscar en el catálogo un código que cubra la acción. Si existe, se usa.
2. Si no, se define `accounting.<entidad>.<read|write>`, una tercera acción solo con `reason`, `scope: organization`, label y description es/en, y a qué paquetes va, con el criterio de conservar el comportamiento. Se agrega a la constante `AccountingPermissions`.
3. **Fuera del repo, antes del merge:**
   - PR a `tpi-system-compose` (`registry/services.yml`, render y `ci-verify.sh`);
   - PR a `tpi-users` (paquetes de fábrica), o pedido a Identidad;
   - redeploy de Users, que lee el catálogo solo al arrancar.

   Sin eso, en `on` nadie tiene el código y el endpoint responde 403 a todos. Con `authz.catalog-path` configurado, un código no declarado ni siquiera deja arrancar el servicio.
4. **En el repo:**
   - `@PreAuthorize(PERSON)` + `@RequirePermission(código, legacyRoles)`;
   - la regla de recurso en el servicio (propio, Cursos);
   - la fila en `EndpointPermissionMatrixTest` (rol × endpoint en `on`, `ALLOW`/`DENY` sueltos);
   - el caso A↔B.

   Una regla de ArchUnit nueva falla el build si una ruta de persona no tiene `@RequirePermission`.
5. **Aviso:** las organizaciones que copiaron un paquete propio **no reciben el código nuevo solas**: hay que avisarles, o se queda sin acceso quien usa ese paquete.

**Endpoint para servicios nuevo:** scope, no permiso. Es un `offers` en Compose y una constante en `ServiceScopes`, como hoy; la organización sale de la fila.

**Evento nuevo:** `organization_id` sale de la fila al escribir el outbox (el relay la pone en el sobre y el header), y el consumidor la valida antes de `registerIfAbsent`. Se refleja en el AsyncAPI en el mismo PR.

**Costo a tener en cuenta:** cada permiso nuevo depende de dos repos ajenos y de un redeploy de Users. Conviene declararlo en Compose apenas se diseña la feature, no al final.
