# TPI

Este proyecto es parte del Trabajo Práctico Integrador (TPI) realizado durante el año 2026, 
de la asignatura Programación IV y Metodología de Sistemas II de la carrera 
"Tecnicatura Universitaria en Programación" de la 
"Universidad Tecnológica Nacional - Facultad Regional Córdoba".

## Accounting (Tema 08)

Microservicio de la plataforma educativa gamificada. Responde una pregunta: **¿cuánto tiene el
alumno y por qué tiene exactamente eso?** En algunos documentos aparece con nombres anteriores
("Banco", "Coins / Wallet"): es el mismo servicio.

Por cada alumno y curso (`StudentAccount`) guarda:

- **Monedas:** saldo total, reservado y disponible, con un ledger inmutable de movimientos.
- **Vidas:** vidas actuales, perdidas y reservadas, con su propio ledger.
- **Ítems:** el inventario de lo que compró el alumno y su estado (disponible, equipado,
  reservado para un desafío, consumido o revocado).
- **Reservas en dos fases:** holds de monedas para Mercado y de vidas para los desafíos de Motor
  (`PENDING` → `COMMITTED` o `RELEASED`).

No calcula valores, no define el catálogo ni matricula: recibe los valores ya resueltos de los
otros servicios, los valida y los registra. El detalle de qué hace y qué no está en
[`CLAUDE.md`](CLAUDE.md), "Qué hace este servicio".

## Stack

- Java 21, Spring Boot 4, Spring Data JPA y Spring Security.
- MySQL 8.x, con el esquema migrado por Flyway al arrancar.
- Kafka con patrón outbox e idempotencia por evento (contrato de la plataforma: `contratos-kafka`).
- Registro en Eureka; toda llamada HTTP entra por el API Gateway, en `/api/accounting/**`.
- Observabilidad: Actuator y Prometheus (puerto de management `8091`), logs con Log4j2 y trazas con
  Micrometer Tracing.

## Cómo levantarlo

1. MySQL local: `cd .compose && docker compose up -d`. Las credenciales de desarrollo están en
   `.compose/.env.example`.
2. El servicio, parado en la raíz del repo: `./mvnw spring-boot:run -Dspring-boot.run.profiles=dev`.
   Sin un perfil no arranca, a propósito (#252).
3. Contra la plataforma (mesh de Tailscale, Eureka, Gateway y Vault): skill `/preparar-plataforma`.

La app escucha en el puerto `8090`. El único endpoint sin identidad es
`GET /api/accounting/public/ping`.

## Cómo probarlo

`./mvnw verify` corre los tests (unitarios y de integración con Testcontainers contra MySQL y
Kafka, así que necesita Docker), Checkstyle, PMD y el mínimo de cobertura de JaCoCo. Antes de pedir
revisión de un PR a `develop`, seguir el skill `verificar-antes-de-pr`. El resto de los comandos
está en [`COMMANDS.md`](COMMANDS.md).

## Documentación

| Qué | Dónde |
|---|---|
| Reglas vigentes y pendientes abiertos | [`CLAUDE.md`](CLAUDE.md) |
| Modelo completo (tablas, flujos, eventos) | [`docs/accounting-modelo.md`](docs/accounting-modelo.md) |
| Endpoints, roles, scopes y flags | [`docs/app_doc/endpoints.md`](docs/app_doc/endpoints.md) |
| Contrato OpenAPI (generado) | [`docs/api_doc/swagger.json`](docs/api_doc/swagger.json) |
| Contrato de eventos Kafka | [`docs/contracts/accounting-service.asyncapi.yaml`](docs/contracts/accounting-service.asyncapi.yaml) |
| Catálogo de errores | [`docs/api_doc/error-catalog.md`](docs/api_doc/error-catalog.md) |
| Flags de configuración | [`docs/app_doc/feature-flags.md`](docs/app_doc/feature-flags.md) |
| Seguridad y autorización | [`docs/account-security.md`](docs/account-security.md) |
| Métricas, logs, trazas, auditoría y alertas | [`docs/observability/`](docs/observability/) |
| Runbooks de operación | [`docs/runbooks/`](docs/runbooks/) |
| Planes de prueba | [`docs/test-plans/`](docs/test-plans/) |
| Reglas de arquitectura (ArchUnit) | [`docs/architecture-rules.md`](docs/architecture-rules.md) |
| Historia de decisiones | [`docs/decisiones.md`](docs/decisiones.md) |
