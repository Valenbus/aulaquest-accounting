# AulaQuest · Accounting

Microservicio **Accounting** de **AulaQuest**, una plataforma de aprendizaje gamificada construida con arquitectura de microservicios como Trabajo Práctico Integrador 2026 de **Programación IV** y **Metodología de Sistemas II** (Tecnicatura Universitaria en Programación, UTN FRC).

Este repositorio reúne el backend del servicio y las pantallas de accounting del frontend compartido. Lo desarrolló el equipo del Tema 08, del que formé parte.

## Qué es AulaQuest

AulaQuest es una plataforma educativa **multi-institución**: cada universidad o instituto funciona como una organización aislada, con sus propios usuarios, dominios de email y marca. Dentro de cada una, docentes y alumnos usan una experiencia de aprendizaje gamificada:

- Los alumnos resuelven **desafíos** (teóricos, prácticos y corregidos con IA) dentro de un **roadmap** de cada curso.
- Aprobar desafíos da **monedas**; desaprobar puede costar **vidas**.
- Con las monedas compran **ítems** en un **mercado** (por ejemplo, un escudo que absorbe un desaprobado) y créditos de IA.
- Además hay comunidad, chat, notificaciones, ranking y paneles de administración para docentes y gestores.

### Arquitectura

La plataforma la construyeron varios equipos de 12 personas trabajando en paralelo, cada uno dueño de un microservicio en su propio repositorio.

```
                    Frontend (Angular)
                           │
                      API Gateway  ── autentica y propaga la identidad
                           │
   ┌────────┬────────┬─────┴──────┬────────┬─────────┬────────┐
 Users   Courses  Desafíos   Accounting  Market   Roadmap   ...
   └────────┴────────┴─────┬──────┴────────┴─────────┴────────┘
                           │
                   Kafka (bus de eventos)
```

| Servicio | Responsabilidad |
|---|---|
| Users | Identidad, organizaciones y roles |
| Courses | Cursos y cohortes |
| Desafíos (motor, teóricos, prácticos) | Resolución y corrección de desafíos, con cliente de escritorio en Electron |
| Sandbox | Ejecución de código |
| LLM | Corrección y moderación con IA |
| **Accounting** | **Monedas, vidas e inventario de cada alumno (este repo)** |
| Market | Catálogo de ítems y subastas |
| Roadmap, Community, Chat, Notifications, Backoffice | Recorrido de aprendizaje, comunidad, mensajería, alertas y mails, administración |

Infraestructura común:

- **API Gateway** como única puerta de entrada HTTP; cada servicio se registra en **Eureka**.
- **Kafka** como bus de eventos, con un tópico por dominio y su dead-letter topic.
- **HashiCorp Vault** para secretos y **Tailscale** para que cada equipo conecte su micro al servidor compartido.
- **Docker Compose** para levantar la plataforma completa en una sola máquina.
- Frontend único en **Angular 22** (zoneless, signals), con una librería de componentes propia publicada en GitHub Packages.

## El servicio Accounting

Responde una pregunta: **¿cuánto tiene el alumno y por qué tiene exactamente eso?**

Por cada alumno y curso guarda:

- **Monedas:** saldo total, reservado y disponible, con un ledger inmutable de movimientos.
- **Vidas:** actuales, perdidas y reservadas, con su propio ledger.
- **Ítems:** el inventario del alumno y su estado (disponible, equipado, reservado, consumido o revocado).

No calcula precios ni recompensas: recibe los valores ya resueltos por los otros servicios, los valida y los registra.

Decisiones de diseño:

- **Ledgers inmutables:** nunca se modifica ni se borra un movimiento; una corrección es un asiento compensatorio nuevo.
- **Reservas en dos fases** (hold, luego commit o release): las compras del mercado reservan monedas y los desafíos reservan vidas hasta conocer el resultado.
- **Mensajería confiable:** patrón outbox para publicar en Kafka e idempotencia por evento al consumir.
- **Seguridad:** el gateway autentica y Accounting autoriza cada operación con Spring Security según la identidad que recibe.
- **Resiliencia:** circuit breaker y bulkhead con Resilience4j en las llamadas a otros servicios.
- **Observabilidad:** métricas con Prometheus, trazas distribuidas con OpenTelemetry, logs con Log4j2, alertas y runbooks de operación.
- **Calidad:** tests unitarios y de integración con Testcontainers (MySQL y Kafka), reglas de arquitectura con ArchUnit, cobertura mínima con JaCoCo, Checkstyle, PMD y CI con GitHub Actions.

### Frontend

En `frontend/` está la sección de accounting de la aplicación Angular compartida:

- **Billetera del alumno:** monedas, vidas e historial de movimientos.
- **Inventario:** mochila de ítems con un visor 3D hecho en Three.js; desde ahí el alumno equipa los ítems.
- **Panel de economía para docentes:** resumen y totales del curso, movimientos y ajuste de monedas.

Es una parte de una aplicación más grande, así que no compila sola: depende del núcleo de la app y de la librería de componentes compartida.

## Tecnologías

| Capa | Stack |
|---|---|
| Backend | Java 21, Spring Boot 4, Spring Data JPA, Spring Security, Spring Cloud (Eureka), Resilience4j |
| Datos y mensajería | MySQL 8, Flyway, Kafka |
| Observabilidad | Actuator, Prometheus, Micrometer Tracing + OpenTelemetry, Log4j2 |
| Tests y calidad | JUnit 5, Testcontainers, ArchUnit, JaCoCo, Checkstyle, PMD |
| Frontend | Angular 22 (standalone, zoneless, signals, `httpResource`), TypeScript, Three.js, Vitest |
| Infraestructura | Docker, Docker Compose, GitHub Actions |

## Estructura

```
backend/    Microservicio Accounting (Spring Boot)
frontend/   Sección de accounting del frontend de AulaQuest (Angular)
```

## Cómo levantar el backend

Requisitos: Java 21 y Docker.

```bash
cd backend
cd .compose && docker compose up -d && cd ..          # MySQL local
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev # http://localhost:8090
./mvnw verify                                         # tests y controles de calidad
```

La documentación técnica completa (modelo de datos, endpoints, contratos de eventos, seguridad y operación) está en [`backend/docs/`](backend/docs/) y en [`backend/README.md`](backend/README.md).
