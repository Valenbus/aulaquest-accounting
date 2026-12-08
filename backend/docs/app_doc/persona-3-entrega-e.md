# Persona 3 — Entrega E: historial de vidas

## Alcance

Los dos endpoints de historial de vidas de `accounting-modelo.md` §3. No se agregó ningún endpoint de detalle ni de reversión.

| Método y ruta | Acceso |
|---|---|
| `GET ${app.api.private-path}/courses/{courseId}/accounts/me/lives-movements` | `STUDENT`, sobre su propia cuenta |
| `GET ${app.api.private-path}/courses/{courseId}/accounts/{studentId}/lives-movements` | `ADMIN` |

`PROFESSOR` no tiene acceso: el modelo lo limita al estado de cuenta, que es de Persona 1.

## Archivos

| Archivo | Qué es |
|---|---|
| `controllers/lives/LivesHistoryController.java` | Los dos endpoints, con `@PreAuthorize` (capa 1). |
| `services/lives/LivesHistoryService.java` + `services/impl/lives/LivesHistoryServiceImpl.java` | Caso de uso: identidad, cuenta y paginado. |
| `dtos/lives/LivesHistoryQuery.java` | Validación de `page`, `size`, `from` y `to`. |
| `dtos/lives/LivesHistoryPage.java` | Envoltura paginada (`content`, `page`, `size`, `totalElements`, `totalPages`; en el JSON `total_elements` y `total_pages`). |
| `exceptions/lives/InvalidLivesHistoryQueryException.java` | `400 INVALID_QUERY`, resuelto por el `GlobalExceptionHandler` sin tocarlo. |
| `test/.../lives/LivesHistoryIntegrationTest.java` | 11 tests HTTP de punta a punta, con MySQL 8. |
| `test/.../lives/LivesHistoryContextTest.java` | Cuándo se carga el historial: los dos flags, uno solo o ninguno, y que `application.properties` lo declare en `false`. |

## Flags

`app.lives.history.enabled`, declarado en `application.properties` en `false` (G12-HU82, 2026-10-06), también en dev. El servicio usa el `AccountIdentityProvider` de Persona 1, que desde la #190 se carga siempre. **Hay que prender los dos flags** porque el servicio y el controller del historial se cargan solo con `app.lives.history.enabled` y `app.accounts.queries-enabled`. Ese flag de Persona 1 también prende la autorización contra Cursos (`CourseAuthorizationPort`); su adaptador real ya está incorporado y mantiene pendiente la prueba en la mesh.

- **Guarda:** `LivesHistoryController` y `LivesHistoryServiceImpl` se cargan solo con los **dos** flags en `true`. Si se prende solo el del historial, la aplicación arranca igual y el historial queda apagado. Antes, sin la identidad de Persona 1, el contexto no arrancaba. Lo prueba `LivesHistoryContextTest`: sin historial con la configuración por defecto, cargado con los dos flags y apagado con uno solo.
- **Prendido en prod (2026-10-10, #194, G12-HU82 T02):** `application-prod.properties` lo pone en `true`, justo después de que Meli prendiera ahí las consultas de cuenta (#187, su M0.5). En el perfil base y en dev sigue en `false`. `LivesHistoryContextTest.productionTurnsTheHistoryOnTogetherWithTheAccountQueries` fija que prod tenga los dos flags.
- **Tests:** `LivesHistoryIntegrationTest` prende los dos flags, la combinación con la que está prendido en prod (en el perfil base los dos siguen en `false`), y simula Cursos con `@MockitoBean`, igual que `RankingSummaryIntegrationTest`. El historial no consulta Cursos.

## Reglas

- **Identidad:** en `/me`, el `studentId` sale de la identidad verificada del Gateway (`X-User-Id` más tipo de principal y roles), nunca de un parámetro. Un alumno que pide `/me` con otro `courseId` ve su propia cuenta en esa cohorte, no la ajena. La ruta explícita es solo para `ADMIN`.
- **Alcance:** siempre se busca por `studentId` + `courseCohortId`. Nunca se mezclan cohortes.
- **Paginado:** `page=0`, `size=20` por defecto y tamaño máximo `JpaLivesLedgerRepository.MAX_PAGE_SIZE = 100`, igual que monedas e inventario. El orden es fijo, `createdDatetime DESC, id DESC`, y el cliente no lo puede cambiar.
- **Fechas:** `from` y `to` en ISO-8601 con zona. `from` es inclusivo y `to` exclusivo, con el mismo criterio para las filas y para el conteo. Se rechaza la ventana invertida o vacía (`from >= to`), como en monedas.
- **Errores:** página negativa, tamaño fuera de `1..100`, página fuera de rango y ventana inválida responden `400 INVALID_QUERY`. **Cambió el 2026-11-06 (B14):** una página fuera de rango (por ejemplo `page=21474837&size=100`) ya no es un error: responde `200` con una página vacía y el total real, igual que todos los endpoints paginados. Una fecha mal formada responde `400 INVALID_PARAMETER`. Sin identidad, `401`. Con un rol no permitido, `403`.
- **Cuenta inexistente:** responde página vacía, igual que el historial de monedas (`CoinsHistoryServiceImpl`). **Cambió el 2026-10-28:** ahora es 404 (`ACCOUNTING_ACCOUNT_PROVISIONING` en `/me`, `ACCOUNTING_ACCOUNT_NOT_FOUND` en la de ADMIN), ver `endpoints.md`, "Alumno sin cuenta". Una falla de base no es una página vacía: se propaga como error.
- **Contenido:** cada fila tiene `id, quantity, livesAfter, movementType, sourceReferenceId, description, createdDatetime (UTC), reversionOfId, reversedByEntryId` (`LivesLedgerEntryView` de la Entrega B; nombres Java, el JSON los publica en snake_case: `lives_after`, `movement_type`, etc.). Los asientos de cantidad cero se muestran. No se exponen ni `studentId` ni `accountId`. **Desde el 2026-11-07 (B9):** en `/me`, `description` sale nula en `LIFE_REVERSAL`: es el motivo que escribió el profesor o el ADMIN al revertir el intento (`CHALLENGE_REVERSED`), texto libre que puede traer datos personales, igual que en el historial de monedas (`coins-reference.md`, 2.2). La ruta `/{studentId}` (ADMIN) lo trae completo.
- **Consistencia:** la página y el conteo se leen en la misma transacción de solo lectura. `reversedByEntryId` se resuelve en la misma consulta de la página, sin una consulta por fila (Entrega B).
- Las cuentas inactivas conservan su historial.

## Pruebas

| Caso del plan (grupo G) | Test |
|---|---|
| G.62: `/me` usa la identidad; G.71: asientos cero visibles, sin campos ajenos | `studentReadsOwnHistory` |
| G.63: un alumno no lee historial ajeno | `studentCannotReadAnotherStudent` |
| G.63: ADMIN sí; G.64: cohortes separadas; G.66: cuenta inexistente da 404 (página vacía hasta el 2026-10-28) | `adminReadsExplicitStudent` |
| G.63: PROFESSOR no | `professorIsForbidden` |
| Sin identidad del Gateway | `requiresGatewayIdentity` |
| G.67: paginado y límite | `rejectsInvalidQueries`, `filtersByWindow` |
| G.68: `from`/`to` con el mismo criterio en filas y conteo | `filtersByWindow` |

Los grupos G.69 (reversión fuera de la ventana) y G.70 (sin consulta por fila) ya están cubiertos por el repositorio en `LivesLedgerPersistenceIntegrationTest` (Entrega B).
