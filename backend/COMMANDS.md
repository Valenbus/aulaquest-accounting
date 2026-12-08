# Comandos

Todos se corren parado en la raíz de `tpi-accounting` con el wrapper (`./mvnw`, o `mvnw.cmd` en
Windows sin Git Bash), que fija Maven 3.9.15 para todo el equipo. La CI usa `mvn` directo.

### 1. Verificación completa (antes de pedir revisión)
```bash
./mvnw verify
```
- Corre los tests unitarios y de integración (Testcontainers contra MySQL y Kafka: necesita Docker),
  Checkstyle, PMD y el mínimo de cobertura de JaCoCo (80 % de líneas en `services/impl/accounts` y
  `controllers/accounts`). Cualquiera de los cuatro corta el build.
- Tarda bastante: correrlo en segundo plano y sin otro build con Testcontainers al mismo tiempo.
- La CI no lo corre en los PR a `develop`: antes de pedir revisión, seguir el skill
  `verificar-antes-de-pr`. Un cambio que es solo documentación (`docs/`, `*.md`) queda exento.
- Si `docs/api_doc/swagger.json` aparece modificado después, cambió un endpoint o un esquema: va en el
  mismo PR.

---

### 2. Tests de una clase (mientras se trabaja)
```bash
./mvnw test -Dtest=NombreClase
./mvnw test -Dtest='ClaseA,ClaseB'
```
- Para iterar rápido. Nunca reemplaza al `verify` completo.
- Con `-Dtest`, las reglas de ArchUnit que leen el bytecode de todo el proyecto pueden fallar: no
  sacar conclusiones de esas.

---

### 3. Solo los controles de calidad
```bash
./mvnw -DskipTests verify
```
- Checkstyle y PMD sin correr los tests. Reportes en `target/checkstyle-result.xml` y `target/pmd.xml`.

---

### 4. Chequeo de migraciones
```bash
git fetch origin
bash .github/scripts/check-migrations.sh origin/develop
```
- Obligatorio si el diff toca `src/main/resources/db/migration/`. Las reglas de esquema las controla
  además `SchemaConformanceTest`, dentro del `verify`.

---

### 5. Levantar el servicio en local
```bash
cd .compose && docker compose up -d && cd ..
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```
- `dev` corre contra el MySQL de `.compose`, no H2. Sin perfil el servicio no arranca, a propósito.

---

### 6. Javadoc (solo en ramas `release/*`)
```bash
./mvnw javadoc:javadoc
```
- Lo escribe en `docs/java_doc`. Maven crea o modifica archivos: commitearlos en el mismo `release/*`.
- Lo que hay hoy en `docs/java_doc` es el de la plantilla inicial (paquete `ar.edu.utn.frc.tup.lc.iv`),
  no el de este servicio: se regenera en el próximo release.

---

### 7. Código duplicado (CPD)
```bash
./mvnw pmd:cpd
```
- Reporte en `target/site/cpd.html`.
