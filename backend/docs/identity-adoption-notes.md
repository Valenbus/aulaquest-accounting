# Adopción multi-organización: lo que no cerró

Acompaña a [`identity-adoption-plan.md`](identity-adoption-plan.md). Rama `feature/identity-multiorg-adoption`, estado al 21/10/2026.

## Bloqueantes para sacar el PR de draft

| # | Bloqueante | Efecto | Quién / próximo paso |
|---|---|---|---|
| B1 | El `authz-starter` no está publicado en ningún repositorio Maven. **Resuelto por ahora:** el `0.1.0` está vendorizado en `.mvn/tpi-libs` (jar, pom y checksums del tag `authz-starter-v0.1.0` de `tpi-users`), con `checksumPolicy=fail` y snapshots deshabilitados. | La CI, el build de Docker y un clone fresco compilan sin instalar nada. Queda la deuda de un binario en el repo y de sacarlo cuando Identidad publique el artefacto. `.gitattributes` excluye esa carpeta de la conversión de fin de línea: con `core.autocrlf=true` el `.pom` llegaba con CRLF y el checksum fallaba. | Identidad lo publica (GitHub Packages); ahí se borra `.mvn/tpi-libs` y vuelve la versión publicada. |
| B2 | El `develop` de Compose ya declara `users.authz.read` en los `needs` de `accounting-service` y los permisos `accounting.*` en el catálogo (verificado el 2026-11-07; su `main` va atrás y no los tiene). `accounting.coins.grant` también está, para ADMIN y PROFESSOR (tpi-system-compose#363, mergeada el 2026-11-08). Al catálogo no le falta nada para `on`. | Con `AUTHZ_MODE=shadow` u `on` el servicio no arranca sin `USERS_AUTHZ_BASE_URL`. Hoy el default es `off` en todos los perfiles. | PR a `tpi-system-compose` con el bloque de la sección (c) del plan; sembrar el cliente (`seed-service-client-v2.sh --team accounting accounting-service users.authz.read`). |
| B3 | **P1, resuelta el 2026-11-07:** el catálogo separa los permisos propios (`*-self.read`, ESTUDIANTE) de los de otro alumno (`coins.read`, `lives.read`, `inventory.read`, solo ADMIN). Fuente: `registry/services.yml` del `develop` de Compose (`default_packs`). Ya no bloquea `on`. | Ya no en el catálogo. Pero Users siembra cada par (pack, código) **una sola vez** y nunca quita uno (`docs/runbooks/permission-catalogue.md` de `tpi-users`): un ambiente donde el pack ESTUDIANTE ya recibió `coins.read`, `lives.read` o `inventory.read` con el catálogo viejo los conserva. Las rutas `/{studentId}` mantienen la guarda de ADMIN en el servicio como segunda defensa. | Antes de `on` en cada ambiente: confirmar en Users que el pack ESTUDIANTE no tiene esos tres códigos, y quitarlos si los tiene. `accounting.accounts.inspect` ya no hace falta. |
| B4 | Courses declara `organization_id` obligatorio en los eventos de cohorte (`docs/KAFKA-EVENT-CONTRACTS.md` de tpi-course, consultado el 2026-11-18). El `X-Organization-Id` del Gateway ya está: tpi-api-gateway#68 se mergeó el 28/10, igual que la base de Identidad (tpi-users#186). | Ya no hay ventana de legado (borrada el 2026-10-28, `0cab2510`): un `STUDENT_ENROLLED` sin `organization_id` va al DLT y no crea la cuenta. | — |

## Decisiones revisables

| # | Qué | Cuándo se revisa |
|---|---|---|
| **P9** | `organization_id` en query de las rutas M2M es **opcional**: si viene y no coincide con la fila, la respuesta es la de un recurso inexistente; si no viene, manda la fila. | **Pasa a obligatorio** cuando Motor, Mercado y Roadmap confirmen que lo mandan. La métrica `accounting.accounts.organization.assertion` (`present`/`absent`/`invalid`, panel en la fila Cuentas del dashboard) muestra quién falta: cuando `absent` queda en cero se hace el cambio, aparte. |
| P3 | La organización sale como header Kafka `organization_id` **y**, desde el 2026-10-22, como 7.º campo del sobre (`organization_id`, al final), con el mismo valor: Motor la lee solo del sobre (#351, su `EventOrganizationGuard` en tpi-engine-challenge#346). Decisión de la usuaria (opción A), a pesar de la v11. Al leer, Accounting acepta el header o un campo `organization_id` del sobre (si vienen los dos, tienen que coincidir). | **Notifications aceptó el campo** y lo documentó en su `develop` como 7.º campo opcional, con la regla de que un consumidor no rechaza el sobre por traerlo (tpi-notifications#290, cerrada el 24/10 con su #296). Falta que publiquen la **v12** en el Skill Hub, que al 24/10 sirve la v11 con 6 campos exactos: se los pedimos en un comentario de esa issue. **El bloqueo de despliegue por Mercado se levantó el 25/10:** su PR tpi-market#320 (mergeada a su `develop`) tolera campos desconocidos, y su sobre ya declara `organization_id` (verificado el 28/10). |
| P6 | `accounting.coins.reverse` se declara sin endpoint; el handler de reversión sigue apagado. | **Hito cercano: prender la reversión.** Antes hay que validar con Users el permiso del actor (sensible, sin gracia), la organización del actor y del sobre, el rechazo con Users caído, la auditoría del permiso y el `producer`. La lista completa está en la sección (f) del plan. Mientras tanto, `ReversalAuthorizationGuard` hace fallar el arranque si el handler está prendido y `authz.mode` no es `off`. |
| P13 | Sin acceso de soporte para cuentas de plataforma. | Cuando Users ofrezca `users.support-grants.read` en Compose. |

## Diferencias con el plan aprobado

1. **P8 (cierre de Motor con una organización ajena → DLT): implementado a medias.** Un mensaje con la organización mal formada, contradictoria (header contra sobre) o ausente va al DLT antes del handler y de la idempotencia. Pero un mensaje con una organización **válida** que nombra una cuenta de otra organización **no** va al DLT: el filtro del repositorio no encuentra la cuenta y sigue el camino de "cuenta inexistente" de cada handler (por ejemplo `LIQUIDATION_REJECTED` con `ACCOUNT_NOT_FOUND`, publicado en la organización del mensaje). No filtra nada: es la misma respuesta que con una cuenta que no existe. Distinguirlo exige leer la cuenta sin filtro en cada handler antes de la idempotencia; queda para decidir si vale el cambio.
2. **Corte entre pasos.** La lectura de `X-Organization-Id` quedó en el paso 1 (las consultas filtradas la necesitan) y el rechazo en el paso 2, como hizo Theoretical. `outbox_events`, `processed_events` y `audit_entries` pasaron al paso 4 porque su organización sale del mensaje.
3. **PAR-12 ya no viene de Backoffice.** Desde el 20/10 se lee de Cursos por cohorte (`CourseLifeParametersClient`, `GET /api/course/course-cohorts/{id}/parameters/PAR-12`), y el listener de `administration.events` está apagado. P4 sigue igual (PAR-12 es de plataforma: su idempotencia corre en el alcance `PLATFORM`), pero la llamada a Cursos va a necesitar `organization_id` cuando Cursos la exija a los servicios, como la de membership (B4). `course.parameters.read` tampoco figura en los `needs` de `accounting-service` en el `develop` de Compose.
4. **`audit_entries`:** la organización se toma del trabajo que arma la línea (`OrganizationContext`), no se busca por la cuenta. Una línea de un job global sin alcance queda `NULL` aunque nombre una cuenta; las de los jobs que tocan cuentas (vencimiento de holds) corren dentro de la organización de esa cuenta.
5. **La ventana de legado se cerró antes de lo planeado.** El plan (sección (d)) preveía `LegacyOrganizationPolicy` hasta el 2026-12-31 y un contador `accounting.messaging.legacy_organization`. La política se borró el 2026-10-28 (`0cab2510`, "remove TUP defaults, backfills and fallbacks") y el contador nunca se construyó: hoy un mensaje sin `organization_id` es mal formado y va al DLT (`InboundEventDispatcher`). No existe `app.messaging.legacy-organization.*`.
6. **Las llamadas de servicio sin organización le mandan a Cursos `organization_id=` vacío.** Pasa en las dos rutas M2M que consultan la cohorte, el ranking (`GET /courses/{courseId}/accounts`) y el detalle público: P9 deja la organización opcional en la query, el interceptor deja pasar al servicio sin ella y `GatewayCourseAuthorizationAdapter.organization()` resuelve `OrganizationContext.current().orElse("")`. Hoy no rompe nada: el `develop` de Cursos no declara ese parámetro y lo ignora. Cuando Cursos lo exija, su rama (tpi-course#202) trata el valor vacío como TUP y responde 404 para una cohorte de otra organización, y nuestro adaptador traduce ese 404 a una negación (403), no a un 503. En la práctica P9 ya es obligatorio en esas dos rutas: los consumidores (Motor, Mercado, Roadmap) tienen que mandar la organización antes del despliegue conjunto. Lo cubre `withoutOrganizationTheRankingAndPublicDetailCallsSendItBlank` en `GatewayCourseAuthorizationAdapterTest`, porque los tests de MVC corren con `TupOrganizationExtension` y nunca ejercitan ese camino. La llamada de PAR-12 tiene el mismo `orElse("")` (punto 3).
7. **ArchUnit** analiza solo nuestras clases (`DoNotIncludeJars`): el starter comparte el prefijo de paquete y hace lo que nuestras reglas prohíben en nuestro código (su propio `RestClient`, su `@KafkaListener` de invalidación, el MDC). Está en `docs/architecture-rules.md`.

## Fuera de esta entrega

- Consumo de `users.events` (`ORGANIZATION_SUSPENDED` y `ORGANIZATION_REACTIVATED`): los jobs siguen recorriendo cuentas de una organización suspendida, aunque el Gateway ya corta el HTTP.
- Invalidación de permisos por `PERMISSIONS_CHANGED`: cableada en el starter y apagada (`AUTHZ_KAFKA_ENABLED=false`). Prenderla exige un `INSTANCE_ID` único por réplica en Compose.
- `authz.catalog-path`: no está configurado. Un código mal escrito no se detecta al arrancar hasta que Compose monte el `permissions.json` generado.
- Campos de `authz.decision` en el log: nuestro layout de Log4j2 no imprime los key-values de SLF4J 2, así que `authz.shadow.diff` aparece sin sus campos. Cambiar el patrón afecta todas las líneas; queda para el equipo.
- Las líneas de log de `authz.decision` y `authz.shadow.diff` no se revisaron en la plataforma: solo hay tests con un `PermissionSource` de prueba.
- `CLAUDE.md` todavía cita `contratos-kafka` v10; la copia local quedó en v11 (sync del Skill Hub). Las referencias se actualizan aparte.
- Stack local de dos organizaciones (`m10-local`): no incluye Accounting. La matriz A↔B se probó con tests contra MySQL real (Testcontainers), no de punta a punta.

## Cómo se probó

- Tests focales de cada paso, contra MySQL 8 real (Testcontainers) donde toca persistencia o mensajería, y la suite completa una vez después del paso 4. Checkstyle y PMD limpios en cada commit.
- La migración se probó **sobre una base vacía** (todos los tests de integración migran de cero, y `SchemaConformanceTest` revisa columnas, espejos `_audit` y triggers) y **como upgrade** sobre filas sembradas antes (`OrganizationScopeMigrationTest`).
- Tabla rol → permiso: es la del plan, sección (b), y la del mensaje del commit del paso 3. La equivalencia en `off` la prueba `EndpointPermissionMatrixTest`; `on` y `shadow`, `PermissionAuthorizationMvcTest` y `PermissionShadowModeMvcTest`.

## Renumeración de las migraciones de organización (24/10/2026)

`V20261022142703__student_accounts_organization` y `V20261022142800__messaging_and_audit_organization` ordenaban **antes**
que `V20261022160000`/`V20261022160100` y `V20261023193000` de `develop`, y `application-prod.properties` corre con
`spring.flyway.out-of-order=false`: una base que ya aplicó las de `develop` las habría rechazado. Se renombraron
(`git mv`, SQL sin cambios, mismo checksum) a `V20261024030000` y `V20261024030100`, después de la última de `develop`.
Una base que ya aplicó los nombres viejos necesita realinear `flyway_schema_history` (columnas `version` y `script` de
esas dos filas) antes de arrancar con esta versión. Los comentarios internos del SQL siguen nombrando las versiones
viejas, a propósito.

Por la misma razón no se corrige el encabezado de `V20261024030100__messaging_and_audit_organization.sql`, que dice que
el sobre sigue con 6 campos: el código ya publica `organization_id` como 7.º campo (P3) y editar una migración aplicada
le cambiaría el checksum a Flyway. La forma vigente del sobre está en el AsyncAPI y en `EventEnvelope`.
