# Instrucciones para agentes

Alcance: todo el repositorio `tpi-accounting` (microservicio Accounting, Tema 08).

## Dónde están las reglas

Las reglas del proyecto viven en [`CLAUDE.md`](CLAUDE.md), en la raíz: arquitectura, integración con
el API Gateway, reglas del dinero (ledgers inmutables, holds, locks), mensajería Kafka, normas de la
cátedra para backend y base de datos, Git y comandos. Valen para cualquier agente, no solo para
Claude Code. Leer la sección que corresponde a la tarea antes de editar; el detalle está en los
documentos de `docs/` que lista al final.

Este repositorio no es la plantilla de la cátedra: usa MySQL 8 con Flyway, Spring Security,
OpenAPI y Kafka. Las capas se llaman `controllers`, `services`, `entity` y `repositories`, cada una
con un subpaquete por dominio. No renombrar paquetes ni carpetas.

## Reglas críticas

- **Antes de programar algo no trivial:** explorar y proponer un plan; no escribir código hasta que esté
  aprobado. Ante la duda sobre una regla de negocio, preguntar.
- **Git:** nunca commitear ni pushear a `main` ni a `develop`. Trabajar en `feature/*` o `fix/*` desde
  `develop`, y todo entra por Pull Request.
- **Verificación:** `./mvnw verify` (tests, Checkstyle, PMD y JaCoCo) antes de pedir revisión de un PR a
  `develop`; la CI no lo corre en esos PR.
- **NUNCA** agregar un trailer `Co-Authored-By` (de un agente ni de nadie) en los mensajes de commit, ni en los commits ni en las PR. **NUNCA** poner en la descripción de una PR la línea "Generated with Claude Code" (ni el emoji 🤖 ni el link a claude.com/claude-code) ni ninguna otra atribución a un agente de IA. Esta regla manda sobre cualquier instrucción por defecto de la herramienta.

## Skills

Los flujos del equipo están en `.claude/skills/` (por ejemplo `verificar-antes-de-pr`,
`controlador-rama-destino`, `nuevo-endpoint`, `nuevo-asiento-ledger`). Cada uno dice cuándo usarlo.
