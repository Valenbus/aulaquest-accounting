# Autorización de cuentas contra Cursos (M0.1)

Contrato recibido de Cursos el 2026-10-08. Todas las llamadas salen por el `GatewayClient` hacia
`/api/course` (singular). Este recorrido todavía requiere una prueba en la mesh con Cursos real.

| Permiso | Identidad enviada a Cursos | Consulta | Acceso confirmado |
| --- | --- | --- | --- |
| `PARTICIPANT_READ` | Token de servicio de Accounting + `user_id` del alumno | `GET /api/course/course-cohorts/{id}/membership?user_id={actorId}` | Misma cohorte, `role=STUDENT` y `can_read=true` |
| `TEACHING` | Token de servicio de Accounting + `user_id` del docente o gestor | `GET /api/course/course-cohorts/{id}/membership?user_id={actorId}` | Misma cohorte, `can_read=true` y `role=GESTOR`, `PROFESSOR` o `PROFESSOR_READ_ONLY` |
| `RANKING_READ` | Token de servicio de Accounting (`aud=course-service`, scope `course.enrollment.read`) | `GET /api/course/course-cohorts/{id}` | Misma cohorte, `status=ACTIVE` e `is_active=true` |

La variante de servicio de `membership` responde 200 con `can_read=false` cuando el usuario no
pertenece a la cohorte, y 404 cuando la cohorte no existe. Para `PARTICIPANT_READ`, cualquiera de
esas dos negativas permite leer el histórico solo si Accounting conserva una cuenta de
ese mismo alumno y cohorte con `deletion_reason=COURSE_ARCHIVED` **y** la última versión de
`student_accounts_audit` anterior al archivado muestra `is_active=true`. El archivado también
marca como `COURSE_ARCHIVED` cuentas previamente desmatriculadas: esas conservan un estado
anterior inactivo y no recuperan acceso. Sin historial de auditoría suficiente se deniega.
Las fallas y los timeouts de Cursos nunca activan este respaldo. La consulta de ranking sigue
limitada a cuentas activas de una cohorte activa.

Cursos habilitó `MS` con `course.enrollment.read` para la consulta de cohorte en su
[PR #94](https://github.com/2026-P4-BE/tpi-course/pull/94). Esa ruta devuelve 200 también
para cohortes `DRAFT` y `ARCHIVED`: Accounting comprueba el `id`, `status=ACTIVE` e
`is_active=true` antes de conceder `RANKING_READ`. Una respuesta incompleta o incoherente
se trata como dependencia no disponible; una cohorte no activa se deniega. M0.5 habilita las
consultas en producción; queda pendiente validarlas de punta a punta en la mesh.

En `tpi-course develop` (verificado el 2026-10-09), la consulta de servicio con `user_id` que usa
Accounting solo concede acceso docente cuando Cursos encuentra una asignación en esa cohorte.
El rol global de `GESTOR` existe únicamente en la variante que resuelve a la persona autenticada,
sin `user_id`, y por eso no concede acceso global a través de este adaptador.

Un rechazo explícito se traduce en 403 desde Accounting. Respuestas incompletas, problemas del
token de servicio y fallas de conectividad se traducen en 503 `DEPENDENCY_UNAVAILABLE`. Un 404
`route-not-found` también es una falla de disponibilidad y nunca se confunde con una cohorte
inexistente. El timeout de lectura del cliente compartido al Gateway es de 5 s.

La consulta de cuentas está habilitada en producción mediante el override
`app.accounts.queries-enabled=true` de `application-prod.properties`. La mesh todavía usa el
perfil `dev`; allí se habilita explícitamente con `DEV_COURSE_AUTHORIZATION=true` y requiere un
`APP_CLIENT_SECRET` válido.
