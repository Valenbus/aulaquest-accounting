# Decisiones del archivado de cuentas

Fecha: 4 de noviembre de 2026.

## Estado final de la cohorte

El archivado de una cohorte solo pasa a `COMPLETED` cuando todas sus cuentas
quedaron correctamente inactivas. Una cuenta activa, o una cuenta inactiva con
datos de baja inconsistentes, mantiene el trabajo en `PENDING`.

Las cuentas archivadas llevan el motivo `COURSE_ARCHIVED` y la fecha efectiva
del archivado. Una falla individual no impide procesar las cuentas siguientes:
el worker completa el recorrido, audita `failedAccountCount` y deja el trabajo
pendiente para su recuperación. `failedAccountCount` cuenta solo las cuentas que
fallaron en esa corrida; no es un acumulado. Por eso una corrida puede quedar
incompleta con valor `0` si apareció una cuenta activa por una carrera.

## Holds de Mercado

Cuando se archiva un curso, sus subastas y metas colaborativas abiertas deben
cancelarse y todos sus holds deben liberarse. Las monedas reservadas vuelven a
quedar disponibles.

Accounting libera sus holds al inactivar cada cuenta. Mercado es responsable de
cancelar las subastas y metas colaborativas abiertas, bloquear nuevas operaciones
y reconciliar su estado con esas liberaciones. El contrato entre equipos se
coordina en [tpi-market#357](https://github.com/2026-P4-BE/tpi-market/issues/357).

Accounting no infiere el estado de una subasta o meta ni espera que Mercado
cancele sus operaciones para liberar los holds. Al inactivar una cuenta libera
primero todos sus holds `PENDING`. Si después de hacerlo `reservedBalance` o
`reservedLives` siguen distintos de cero, `AccountReservationsRemainException`
indica un descuadre interno: la transacción se revierte, la cuenta queda activa y
el trabajo sigue `PENDING`. El worker continúa con las demás cuentas y el recovery
la reintenta; el reintento solo puede resolverla después de corregir el descuadre.

## Ejecución del archivado

La aceptación posterior al commit entrega el trabajo a un executor dedicado y
acotado. De esta manera, el recorrido completo de una cohorte no ocupa el hilo
consumidor de Kafka. El salto conserva la organización y la traza que aceptaron
el evento.

El executor serializa con un solo worker los trabajos aceptados después del
commit. La recuperación de arranque y el scheduler periódico corren aparte y
pueden coincidir con él; el procesamiento sigue siendo idempotente por cuenta y
toma su lock antes de escribir.

Si la cola rechaza una tarea o el proceso cae, no se pierde trabajo: la aceptación
ya está persistida y el recovery periódico retoma los trabajos `PENDING`. Al
apagar la aplicación no se espera a que termine la cuenta en curso ni se drena la
cola; cualquier trabajo interrumpido también queda `PENDING` y se recupera al
arrancar.

## Operación y recuperación

Una cuenta que falla se reintenta al arrancar y cada
`app.accounts.archive-retry-fixed-delay` (cinco minutos por defecto), sin límite
de intentos ni backoff. Cada corrida incompleta deja una línea `COHORT_ARCHIVED`
con resultado `REJECTED`, motivo `ARCHIVE_INCOMPLETE` y `failedAccountCount`; cada
falla de cuenta deja además un `ERROR`. Esas son las señales operativas actuales:
no hay todavía una métrica ni una alarma específica.

Si una cohorte permanece `PENDING`, buscar esas líneas por `courseCohortId` y
organización, identificar la cuenta del `ERROR` y corregir la causa. Para
`AccountReservationsRemainException`, reconciliar `reservedBalance` y
`reservedLives` con los holds `PENDING` de la cuenta. No marcar el trabajo como
`COMPLETED` a mano: una vez corregidos los datos, el siguiente reintento archiva
la cuenta y completa la cohorte cuando ya no quedan cuentas sin archivar.

## Consultas públicas de cuentas

La autorización del ranking y del detalle público contra Cursos se ejecuta sin
una transacción local, para no retener una conexión de MySQL durante la llamada
HTTP. Después de autorizar, la consulta al repositorio usa una transacción corta
marcada como `readOnly`.
