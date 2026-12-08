# Runbook: probar la consulta de auditoría por el Gateway en la mesh (HU94 T08)

> **Ejecutado el 2026-10-25, HU94 T08 cerrada.** La corrida usó una instancia local con su MySQL,
> que llama a la plataforma oficial, y sus datos están en
> [resultados/auditoria-mesh-2026-10-25.md](resultados/auditoria-mesh-2026-10-25.md). Los tests
> locales también cubren la consulta y su seguridad (`AuditTrailControllerSecurityTest`,
> `AuditTrailCorrelationMySqlIntegrationTest`, `EndpointPermissionMatrixTest`).

Qué se prueba: que `GET .../courses/{courseId}/accounts/{studentId}/audit-trail` se alcanza por el
Gateway solo con una sesión de ADMIN, que cualquier otro llamador recibe el `ErrorApi` completo como
`application/problem+json`, y que el `trace_id` de una entrada lleva a los logs de su pedido. Detalle
de la consulta en [endpoints.md](../app_doc/endpoints.md), sección Auditoría, y de la correlación en
[audit.md](../observability/audit.md).

## 1. Requisitos

### Del lado de Accounting
- [ ] Desplegado en la mesh con `/preparar-plataforma`. **Una sola instancia a la vez**: coordinar
      antes con el equipo. Desde esta PC, solo como variante `bruno` (Kafka y base aislados).
- [ ] Flags prendidos: `app.audit.store.enabled=true` (guardar las líneas) y
      `app.audit.query.enabled=true` (la consulta). El perfil `prod` los trae prendidos; con otro
      perfil, pasarlos como variables de entorno.
- [ ] Acceso a los logs del contenedor (`docker logs accounting-service`) durante la prueba.

### Del lado de la plataforma
- [ ] `ACCOUNTING-SERVICE` en la allowlist del Gateway (si no, todo responde 404).
- [ ] Tres sesiones reales de la plataforma (cookie `fu_at`): una de **ADMIN**, una de **ALUMNO** y
      una de **PROFESOR**. No copiar los tokens al registro ni a tickets.

### Datos de prueba
- [ ] Una cuenta existente: el `courseId` y el `studentId` de un alumno matriculado en la variante.
      Si no tiene movimientos, la primera consulta igual deja su propia línea `AUDIT_TRAIL_QUERY`.

## 2. Casos

Todos por el Gateway, nunca directo al puerto `8090`. `<trail>` es
`/api/accounting/courses/<courseId>/accounts/<studentId>/audit-trail`. Mandar un `X-Request-Id`
propio en cada pedido (por ejemplo `t08-admin-1`) para encontrarlo en los logs.

| # | Pedido | Esperado |
|---|---|---|
| 1 | `GET <trail>` con la sesión de ADMIN | `200`, página en snake_case (`content`, `page`, `size`, `total_elements`, `total_pages`) |
| 2 | Repetir el 1 | La primera entrada es el `AUDIT_TRAIL_QUERY` del caso 1, con su `request_id` y un `trace_id` de 32 caracteres hexadecimales |
| 3 | `GET <trail>` con la sesión de ALUMNO | `403`, `Content-Type: application/problem+json`, `type` `about:blank`, `code` `FORBIDDEN`, `error` `ACCESS_FORBIDDEN` y `request_id` igual al `X-Request-Id` mandado |
| 4 | `GET <trail>` con la sesión de PROFESOR | `403` con el mismo cuerpo que el 3 |
| 5 | `GET <trail>` sin sesión | `401` del Gateway (`type` `https://tpi.utn.frc/errors/not-authenticated`, sin `error` ni `validation_errors`), que corta antes de llegar a Accounting y devuelve el `X-Request-Id` mandado. Así respondió en la corrida del 2026-10-25 |
| 6 | `GET <trail>?size=abc` con la sesión de ADMIN | `400` `problem+json` con `code` `VALIDATION_ERROR` y `error` `INVALID_PARAMETER`; el campo va en `errors` y `validation_errors` sale vacío |
| 7 | `GET <trail>` con un `studentId` sin cuenta, sesión de ADMIN | `404` `problem+json` con `code` `ACCOUNTING_ACCOUNT_NOT_FOUND` (hasta el 2026-10-28 era `200` con una página vacía) |

## 3. Qué mirar en cada caso

- **Casos 1 y 2, la correlación:** con el `trace_id` de la entrada del caso 2,
  `docker logs accounting-service | grep <trace_id>` tiene que traer la línea
  `AUDIT ... : AUDIT_TRAIL_QUERY` del caso 1, con `requestId=<el X-Request-Id del caso 1>`. Si el
  Gateway manda `traceparent`, el `traceId` es el suyo: buscarlo también en los logs del Gateway.
- **Casos 3 y 4:** en los logs de Accounting no aparece ninguna línea `AUDIT_TRAIL_QUERY` con esos
  `requestId`. El 403 sale antes del caso de uso, así que no deja auditoría.
- **Caso 3:** el cuerpo tiene todos los campos del contrato: `type`, `title`, `status`, `detail`,
  `instance`, `code`, `params`, `errors`, `timestamp`, `error`, `message`, `path`, `request_id` y
  `validation_errors`. Es el mismo cuerpo que prueba `AuditTrailControllerSecurityTest`.
- **Caso 7:** queda una línea `AUDIT_TRAIL_QUERY` sin `accountId` (`-`). Esa fila se guarda pero no
  sale en la consulta por alumno (ver [audit.md](../observability/audit.md)).

## 4. Si algo falla

| Síntoma | Qué revisar |
|---|---|
| `404` en todos los casos | La allowlist del Gateway, o `app.audit.query.enabled` apagado: sin el flag, la ruta no existe |
| `200` pero el caso 2 no muestra la consulta anterior | `app.audit.store.enabled` apagado, o un `ERROR` `Audit entry for AUDIT_TRAIL_QUERY could not be stored` en los logs |
| `403` también con ADMIN | Qué roles llegan en `X-User-Roles`: Accounting no valida el JWT, decide con lo que manda el Gateway |
| `trace_id` vacío | Que el pedido haya pasado por el filtro HTTP: un `NULL` solo debería aparecer en líneas que llegan por Kafka sin `traceparent` |
| `403` con `Content-Type: application/json` | Una versión anterior a la #314 desplegada |

## 5. Registro de la ejecución

Para cada caso: fecha, entorno y variante, rol de la sesión (nunca el token), `X-Request-Id`
mandado, status, `Content-Type`, `code` y `request_id` recibidos. Para la correlación, el
`trace_id` y la línea de log encontrada. Enlazarlo desde la tarea de Taiga (HU94 T08) y marcar el
recorrido como hecho **solo** cuando esos datos existan.
