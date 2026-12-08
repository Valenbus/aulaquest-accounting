# Resultados: compra directa y meta colectiva con Mercado real (HU104 T06, HU57 T03)

| Dato | Valor |
|---|---|
| Fecha y hora (con zona) | 2026-10-25, 20:35 -03:00 |
| Quién ejecutó | Aylen (con Claude Code) |
| Commit de Accounting en la instancia oficial | **NO CONFIRMADO**: esta máquina no corre la instancia oficial (ver "Por qué no se ejecutó") |
| Flags de 1.2 | **NO VERIFICADOS en la instancia oficial.** Sus valores por defecto en `develop` están más abajo |
| Front usado | Ninguno |
| Alumnos y cohorte | NO EJECUTADO: no se consiguieron alumnos de prueba con monedas |

## Resumen

| # | Caso | Resultado | Una línea |
|---|---|---|---|
| A1 | Hold de la compra | NO EJECUTADO | Requiere la instancia oficial y una compra real desde el front |
| A2 | Ítem acreditado | NO EJECUTADO | Ídem |
| A3 | Cobro confirmado | NO EJECUTADO | Ídem |
| A4 | Saldo en el front | NO EJECUTADO | Ídem |
| A-base | Hold `COMMITTED`, asiento `DIRECT_PURCHASE_DEBIT`, cuenta | NO EJECUTADO | La base que hay que leer es la de la instancia oficial |
| B1 | Tres aportes | NO EJECUTADO | Requiere tres alumnos con monedas y una meta publicada |
| B2 | Aumento de un aporte | NO EJECUTADO | Ídem |
| B3 | Cobro en lote | NO EJECUTADO | Ídem |
| B4 | Entrega del ítem | NO EJECUTADO | Ídem |
| B-base | Tres holds `COMMITTED` y tres asientos `COLLECTIVE_PURCHASE_DEBIT` | NO EJECUTADO | Ídem |
| C1 | Meta fallida con devolución | NO EJECUTADO | Ídem |
| Final | Métricas, descuadres y outbox (sección 5) | NO EJECUTADO | Son lecturas de la instancia oficial |

## Por qué no se ejecutó

La guía lo dice en su encabezado y se cumple exactamente: **esta prueba la tiene que correr quien
tenga levantada la instancia oficial de Accounting en la mesh**, porque Mercado manda sus comandos
por el Kafka compartido y solo esa instancia los lee, y porque todo lo que hay que mirar (logs,
métricas de `localhost:8091`, base) es de esa instancia.

Verificado hoy desde esta máquina:

- **La instancia oficial no es esta.** En Eureka, `ACCOUNTING-SERVICE` tiene una sola instancia,
  `accounting-service:8090`, con `hostName accounting-service.tail767776.ts.net`. El sidecar de
  Tailscale de esta máquina es `accounting-service-1.tail767776.ts.net` (el nombre corto ya lo tiene
  otro nodo) y su contenedor de aplicación está `Exited` hace 12 días. Tampoco corre en el server de
  la plataforma (`mk-luisao-02`): ahí no hay contenedor de `accounting-service`.
- **Quién la tiene, no se pudo determinar desde acá:** el `tailscale status` de esta máquina lista 16
  nodos y ninguno es un nodo de microservicio (los `tag:microservicio` no le son visibles). Hay que
  preguntarlo en el grupo.
- **Levantarla desde acá habría sido pisar al equipo**: la propia guía pide "una sola instancia de
  Accounting en la mesh" y coordinar antes. No se hizo.
- Tampoco se consiguieron los datos de prueba del paso 1.3: tres alumnos matriculados **con
  monedas** (que solo se consiguen aprobando desafíos, nunca a mano en la base), un ítem publicado y
  una meta abierta. Eso se acuerda en el grupo antes de correr.

## Lo que sí se verificó (preparación para quien la corra)

**La mesh está viva y los tres servicios que hacen falta están registrados** (leído de Eureka hoy,
2026-10-25 20:30 -03):

| Servicio en Eureka | hostName | Estado |
|---|---|---|
| `MARKET-SERVICE` | `market-service` | UP |
| `ACCOUNTING-SERVICE` | `accounting-service.tail767776.ts.net` | UP |
| `COURSE-SERVICE` | `course-service-1.tail767776.ts.net` | UP |

(También están UP `API-GATEWAY`, `USERS-SERVICE`, `ENGINE-CHALLENGE-SERVICE`, `ROADMAP-SERVICE`,
`BACKOFFICE-SERVICE`, `NOTIFICATIONS-SERVICE`, `PRACTICAL-CHALLENGE-SERVICE`,
`THEORETICAL-CHALLENGE-SERVICE`, `SANDBOX-SERVICE`, `LLM-SERVICE` y `COMMUNITY-SERVICE`.)
El ping del Gateway a Accounting (`GET /api/accounting/public/ping`) responde `200`.

**Los flags del paso 1.2, en el `develop` de hoy** (`f3894d27`; las propiedades no cambian respecto de `f32cc909`). Los tres propios de la compra ya
vienen prendidos sin necesidad de variable; el único que depende del entorno es el de los consumers:

| Flag | En `application.properties` | En `prod` |
|---|---|---|
| `accounting.messaging.consumers-enabled` | `${KAFKA_CONSUMERS_ENABLED:false}` | `${KAFKA_CONSUMERS_ENABLED:true}` |
| `app.holds.commands.enabled` | `true` | (hereda) |
| `app.inventory.writer.enabled` | `true` | (hereda) |
| `app.holds.collective.enabled` | `true` | (hereda) |

O sea: **si la instancia oficial corre con el perfil `prod`, los cuatro están prendidos**. Lo que
igual hay que confirmar al correr es el perfil y el commit de esa instancia, porque el paso 1.1 pide
un `develop` igual o más nuevo que `f3894d27`.

## Base
- Saldos antes (1.3): NO EJECUTADO
- Consultas de la parte A: NO EJECUTADO
- Consultas de la parte B: NO EJECUTADO

## Métricas (sección 5)
NO EJECUTADO.

## Observaciones

1. **Un detalle de la guía que conviene corregir antes de correrla:** el atajo del paso 1.1 es
   `mysqlc() { docker exec -i "$DB" mysql -uaccounting -p accounting "$@"; }`. Con `-p` separado del
   valor, `mysql` pide la contraseña por pantalla, y `docker exec -i` sin TTY no la puede pedir: o
   falla o se queda esperando. Conviene `-p"$DB_PASSWORD"` (con la variable cargada en la terminal,
   nunca escrita en el archivo de resultados) o un `--defaults-extra-file`. Es el mismo tipo de
   detalle que apareció en las otras dos guías de esta tanda.
   **Corregido en la guía (paso 1.1, `MYSQL_PWD`).**
2. **La parte A de esta guía no se puede "simular" con una instancia local**, y está bien que así
   sea: la guía lo advierte. Se descartó explícitamente correr los casos contra la instancia local
   con `.compose` (que fue lo que se usó para las pruebas de revocación y de `equip-summary` del
   mismo día), porque esa instancia no consume del bus compartido y no vería ningún comando de
   Mercado.
3. **Lo que esta corrida no toca:** no se desplegó nada en la mesh, no se levantó ninguna instancia
   de Accounting en el tailnet, no se compró nada y no se escribió una sola fila en ninguna base de
   la plataforma.
4. **Prometheus no está recolectando nada hoy** (verificado el 2026-10-25 en el server): el
   contenedor `prometheus` **no está conectado a ninguna red de Docker**, así que no resuelve
   `eureka` ni los micros. Tiene 3 targets activos, los 3 `down` por fallo de DNS, y el job `eureka`
   no produce ninguno, aunque `ACCOUNTING-SERVICE` esté registrado con su IP de la tailnet y
   `management.port 8091`. **Para esta guía no es bloqueante**, porque la sección 5 lee
   `http://localhost:8091/actuator/prometheus` de la propia instancia y eso sigue funcionando; pero
   cualquier panel de Grafana va a estar vacío, y conviene avisarle a quien administra el server
   antes de correrla.

## Hipótesis de quien ejecutó (opcional)

No hay ningún ❌ que explicar: no es que la compra haya fallado, es que la prueba no se corrió. El
único requisito que falta es organizativo: quién levanta la instancia oficial y con qué alumnos de
prueba, con monedas ya ganadas.

## Para Nacho: qué revisar

Nada de código todavía. Lo que hace falta para que esta guía se pueda ejecutar, en orden:

1. **Definir quién la corre.** Tiene que ser quien tenga la instancia oficial de Accounting en la
   mesh (hoy `accounting-service.tail767776.ts.net`, que no es la máquina de Aylen ni el server de
   la plataforma). Si nadie la tiene, hay que coordinar en el grupo quién la levanta con
   `/preparar-plataforma`, con la regla de una sola instancia a la vez.
2. **Conseguir los datos de prueba del paso 1.3**: tres alumnos matriculados **con monedas** (solo
   se consiguen aprobando desafíos: hay que acordar cómo se las dan), un ítem publicado con stock y
   una meta colectiva abierta con un cierre corto.
3. **Corregir el `mysqlc()` del paso 1.1** (observación 1), que hoy se cuelga pidiendo la
   contraseña. **Corregido en la guía (paso 1.1, `MYSQL_PWD`).**
4. Cuando se corra, confirmar primero el **commit y el perfil** de la instancia oficial: con `prod`,
   los cuatro flags del paso 1.2 ya están prendidos por defecto en el `develop` de hoy.
