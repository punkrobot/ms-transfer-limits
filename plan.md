# Plan de Implementación — `MS-TRANSFER-LIMITS`

> **Ventana de entrega:** 36 horas a partir de la confirmación.
> **Entregable:** Repositorio en GitHub con microservicio Java 27 + Spring Boot 4.2.1 funcional, harness completo de Claude Code, contenedores Docker listos para ejecutar sin dependencias en el host y `README.md` documentando ejecución, decisiones y estrategia agentic-first.

---

## 1. Definición del Problema y Supuestos Explícitos

### 1.1 Objetivo
Construir el microservicio **`MS-TRANSFER-LIMITS`** en Java + Spring Boot (últimas versiones GA disponibles) junto con el **harness de ingeniería para Claude Code** que protege la calidad, el estilo y la seguridad del repositorio:
- `CLAUDE.md`
- `.claude/settings.json`
- Skills propios (`.claude/skills/`)
- Subagente revisor de calidad y vulnerabilidades (`.claude/agents/`)
- Hooks que bloquean `git push` si alguna verificación o la revisión del subagente falla (`.claude/hooks/` + barrera nativa `.githooks/pre-push`)

Se evalúan **por igual** el microservicio y el harness del agente. Criterio explícito de penalización: **si el evaluador descarga el código y no funciona al primer intento, resta puntos.**

### 1.2 Reglas de Negocio y Supuestos Documentados
- Cada cuenta (`accountId`, validado con patrón estricto `^[A-Za-z0-9_-]{1,64}$`) tiene límites configurables por canal (`channelId`: `MOBILE_APP`, `WEB`, `BRANCH`):
  - **Límite diario** (`dailyLimit`, `BigDecimal` `NUMERIC(19, 2)`, `>= 0.01`)
  - **Límite por operación** (`perOperationLimit`, `BigDecimal` `NUMERIC(19, 2)`, `>= 0.01` y `<= dailyLimit`)
- **Supuestos de dominio (a documentar en `README.md`):**
  1. `perOperationLimit` se configura por par `(accountId, channelId)` y debe cumplir `0.01 <= perOperationLimit <= dailyLimit`.
  2. Todos los montos operan en una sola moneda implícita (`MXN`) con precisión exacta de 2 decimales (`@Digits(integer = 17, fraction = 2)`, `@DecimalMin("0.01")`).
  3. El corte del día operativo utiliza zona horaria explícita `America/Mexico_City` mediante `java.time.Clock` inyectable (reset diario natural por columna `usage_date`, sin cron jobs).
  4. Si `PUT` reduce `dailyLimit` por debajo de lo ya consumido ese mismo día, el consumo histórico del día se conserva, `remainingDailyLimit` reporta `max(0.00, dailyLimit - dailyConsumed)` y cualquier nueva transferencia ese día se rechaza.
- **Validación y consumo (`POST /transfer-validations`):**
  - Se **aprueba** solo si `amount <= perOperationLimit` **y** `(dailyConsumed + amount) <= dailyLimit`.
  - Si se aprueba, registra el consumo de forma atómica en el acumulado del día.
  - Si se **rechaza**, **no consume límite** y devuelve el motivo armado con plantillas de **Apache Commons Text**.
- **Concurrencia:** dos o más validaciones simultáneas sobre la misma cuenta y canal **no pueden exceder el límite diario** bajo ninguna condición de carrera (incluyendo la primera operación del día o un `PUT` concurrente).

### 1.3 Endpoints Mínimos

| Método | Ruta | Descripción |
| :--- | :--- | :--- |
| `GET` | `/api/v1/accounts/{accountId}/limits` | Consulta límites configurados y consumo del día por canal |
| `PUT` | `/api/v1/accounts/{accountId}/limits/{channelId}` | Crea o actualiza límites (`dailyLimit`, `perOperationLimit`) de forma atómica |
| `POST` | `/api/v1/accounts/{accountId}/transfer-validations` | Valida límites y, si aprueba, registra consumo diario |
| `GET` | `/actuator/health` | Estado de salud del microservicio (incluyendo conectividad a PostgreSQL) |

> **Nota sobre contrato:** En el enunciado original el parámetro aparece escrito como `{accoundId}`. En HTTP la ruta en ejecución es idéntica (`/api/v1/accounts/123/...`). Se normaliza a `{accountId}` en el código y en el contrato OpenAPI 3, dejándolo documentado en `README.md`.

### 1.4 Stack Técnico Verificado
- **Java & Spring Boot:** **Java 27** (`eclipse-temurin:27-jdk-alpine` para build y pruebas, `27-jre-alpine` para runtime) y **Spring Boot 4.2.1** (con starters modulares de Boot 4: `spring-boot-starter-webmvc`, `spring-boot-starter-webmvc-test`, `spring-boot-starter-flyway`, `spring-boot-starter-data-jpa`, `spring-boot-starter-validation`, `spring-boot-starter-actuator`, `spring-boot-starter-opentelemetry`).
- **Build y Estilo:** Maven Wrapper (`./mvnw`) + Google Java Style verificado en `verify` mediante `spotless-maven-plugin` con versión fija de `google-java-format` compatible con JDK 27.
- **Plantillas de rechazo:** `org.apache.commons:commons-text:1.15.0` endurecido contra sustitución recursiva de valores.
- **Errores:** Formato **RFC 9457** (`ProblemDetail` / `application/problem+json`) tanto en rechazos de negocio como en errores de validación y del framework.
- **Observabilidad:** **OpenTelemetry** (`spring-boot-starter-opentelemetry`, que ya incluye `micrometer-tracing-bridge-otel` y `opentelemetry-exporter-otlp`), `traceId` en logs y respuestas RFC 9457, y **Jaeger** en `docker-compose.yml`.
- **Contrato OpenAPI 3 (fuente única):** `openapi.yaml` estático mostrado en Swagger UI mediante `springdoc-openapi-starter-webmvc-ui:3.3.1` con `springdoc.swagger-ui.url=/openapi/openapi.yaml`. Los controladores no llevan anotaciones OpenAPI, así que el YAML es el único contrato que se mantiene. **No se desactiva `springdoc.api-docs.enabled`**: en springdoc ese interruptor también apaga Swagger UI.
- **Persistencia:** **PostgreSQL 17** (`postgres:17-alpine`) con migraciones **Flyway**.
- **Cobertura:** **>= 90%** únicamente con pruebas unitarias usando **JaCoCo `0.8.16`** (soporte oficial de bytecode Java 27) validado en fase `verify`.

---

## 2. Decisiones Arquitectónicas Clave

### 2.1 Cumplimiento Estricto: Sin Pruebas de Integración en Maven ni Escaneo de Dependencias Activo
El enunciado establece explícitamente: *"Para no consumir tantos tokens omite las pruebas de integración y desactiva el escaneo de dependencias"*.
- **Pruebas en Maven:** Se omiten por completo suites `*IT.java` / Testcontainers / H2. El `pom.xml` ejecuta exclusivamente pruebas unitarias rápidas (`*Test.java`) que alcanzan **>= 90% de cobertura** en segundos y sin base de datos.
- **Escaneo de dependencias:** No se activa ningún escaneo SCA (OWASP Dependency-Check, Trivy u OSV) ni en el build por defecto ni en el CI estándar, evitando consumo de tokens y falsos rojos por bases de CVEs externas el día de la evaluación. El plugin `dependency-check-maven` queda declarado únicamente dentro del perfil `security-scan`, **inactivo por defecto**, para que "desactivado" sea verificable en el `pom.xml` y encenderlo sea una decisión explícita (`./mvnw -Psecurity-scan verify`).
- **Cómo se garantiza la seguridad y el funcionamiento real:**
  1. `maven-enforcer-plugin` valida offline (<0.2 s) que `commons-text` sea `>= 1.15.0` y el JDK sea `>= 27`.
  2. El subagente `security-quality-reviewer` audita código y configuración antes de permitir `git push`.
  3. Un contenedor `smoke` en `docker-compose.yml` verifica los 4 endpoints, la concurrencia real (20 peticiones paralelas contra PostgreSQL 17) y la llegada de trazas a Jaeger.

### 2.2 Uso Seguro de `Apache Commons Text` (`RejectionMessageFormatter`)
Usar un `Map` evita `StringSubstitutor.createInterpolator()` (`CVE-2022-42889`), pero **por defecto `StringSubstitutor` sí evalúa recursivamente placeholders dentro de los valores del mapa** (ej. un `accountId` con valor `"${dailyLimit}"` filtraría variables internas si no se desactiva).

Configuración obligatoria en `RejectionMessageFormatter`:
1. Prohibido `StringSubstitutor.createInterpolator()` y `StringLookupFactory`.
2. Instanciar `new StringSubstitutor(valuesMap)` configurando explícitamente:
   - **`setDisableSubstitutionInValues(true)`** — impide inyección de plantillas en valores controlados por el usuario.
   - **`setEnableUndefinedVariableException(true)`** — detecta en tests cualquier placeholder mal escrito en una plantilla.
   - **`setEnableSubstitutionInVariables(false)`** — mantiene apagada la evaluación de nombres anidados `${${var}}`.
3. Validar `accountId` en frontera con `@Pattern(regexp = "^[A-Za-z0-9_-]{1,64}$")`.
4. Tests unitarios verificando **ambos vectores**: inyección cruzada de variables del mapa (`${dailyLimit}`) y payloads estilo Text4Shell (`${script:javascript:...}`, `${env:HOME}`, `${url:...}`, `${dns:...}`).

### 2.3 Concurrencia en PostgreSQL sin Doble Bloqueo Redundante
1. **`POST /transfer-validations` (`@Transactional`):**
   - Configurar `lock_timeout` de `5s` para nunca dejar hilos colgados, mapeando `PessimisticLockingFailureException` / `LockTimeoutException` a `503 Service Unavailable` con cabecera `Retry-After` en formato RFC 9457. Se elige `503` y no `409`: la petición es válida y puede reintentarse tal cual. El margen de `5s` evita falsos `503` cuando 20 peticiones se serializan en una máquina lenta. Hibernate 7.4 aplica el timeout en PostgreSQL mediante `lock_timeout` de la conexión; se confirma en el smoke test.
   - Adquirir `SELECT ... FOR UPDATE` sobre `account_channel_limits` por `(account_id, channel_id)`. Esto serializa operaciones de esa cuenta + canal (incluyendo contra un `PUT` simultáneo) y permite conocer con exactitud `dailyLimit` y `perOperationLimit` (o lanzar `404` si no existe).
   - Ejecutar `INSERT INTO daily_limit_consumption (...) VALUES (..., 0.00, 0) ON CONFLICT (account_id, channel_id, usage_date) DO NOTHING`.
   - Leer `daily_limit_consumption` (sin segundo `FOR UPDATE` redundante, pues la fila padre en `account_channel_limits` ya serializa el acceso) y evaluar `amount <= perOperationLimit` y `(consumedAmount + amount) <= dailyLimit`.
   - Si aprueba: incrementar `consumed_amount` y `operations_count`. Si rechaza: no modificar estado y lanzar `TransferLimitExceededException` con datos exactos para la plantilla de rechazo.
2. **`PUT /limits/{channelId}` (`@Transactional`):**
   - Usar upsert atómico `INSERT INTO account_channel_limits (...) VALUES (...) ON CONFLICT (account_id, channel_id) DO UPDATE SET ...` para que dos `PUT` concurrentes sobre un canal nuevo nunca fallen con `500 DataIntegrityViolationException`.

### 2.4 Semántica HTTP y Cobertura Total de RFC 9457
- **`POST /transfer-validations` aprobado:** `200 OK` con `{ status: "APPROVED", accountId, channelId, requestedAmount, dailyLimit, perOperationLimit, dailyConsumedAfter, remainingDailyLimit, evaluatedAt }` (sin duplicar `approved: true` y `status`).
- **`POST /transfer-validations` rechazado por límite:** `422 Unprocessable Content` (`Content-Type: application/problem+json`) con `type`, `title`, `status: 422`, `detail` (generado por `Apache Commons Text`), `instance` y propiedades extendidas (`errorCode`, `rejectionReason`, `traceId`, `timestamp`, `limitContext`). *Decisión documentada en `README.md` frente a la alternativa `200 { approved: false }`: al ser un comando que intenta consumir límite y es rechazado por regla de dominio, `422` expresa el rechazo semánticamente en HTTP y ejercita RFC 9457 + Commons Text en el flujo principal.*
- **Errores de validación, dominio y framework (`GlobalExceptionHandler extends ResponseEntityExceptionHandler`):** `400` (Bean Validation, `Channel` inválido en ruta/body, JSON mal formado), `404` (cuenta/canal sin límites o ruta inexistente), `405`, `415`, `503` (timeout de lock, con `Retry-After`) y `500` devuelven siempre `application/problem+json` con `traceId`.

### 2.5 Diseño del Harness de Claude Code (Skills, Subagente y Bloqueo Real de Push)
- **Un solo script de validación determinista (`scripts/quality-gate.sh`):** ejecuta checks estáticos (`createInterpolator`, `StringLookupFactory`, presencia de `setDisableSubstitutionInValues(true)`, ausencia de secretos e **integridad del `pom.xml`**: umbral de JaCoCo en `0.90` y lista de exclusiones sin cambios) y **una sola invocación** a `./mvnw -B -q verify` (que integra `spotless:check`, `enforcer:enforce`, tests unitarios y `jacoco:check >= 90%`). Guarda la salida completa en un log temporal e imprime en `stderr` solo las líneas clave del fallo. Lo reutilizan el skill `/pre-push-review`, `.githooks/pre-push` y GitHub Actions.
- **Revisión y push van separados.** El skill revisa; el `git push` es un comando aparte que custodian los hooks. Un skill es un prompt, no una barrera: incluir el push en él solo añadiría un efecto externo a algo que el modelo puede invocar por su cuenta, y si lo preaprobara con `allowed-tools` se perdería la confirmación humana. Por eso `Bash(git push *)` vive en `permissions.ask`.
- **Conexión real del subagente con el bloqueo de `git push`:**
  - El subagente `.claude/agents/security-quality-reviewer.md` es estrictamente **read-only** (`tools: Read, Grep, Glob`, sin `Bash`). Como no puede ejecutar `git diff`, recibe en el prompt la lista de archivos cambiados. Su respuesta termina siempre con una última línea de formato fijo: `DECISION: APPROVE` o `DECISION: BLOCK`.
  - El skill `/pre-push-review` (`pre-push-review`) orquesta: exigir working tree limpio -> correr `./scripts/quality-gate.sh` (falla rápido antes de gastar tokens en el revisor) -> invocar al subagente `security-quality-reviewer` con la lista de archivos (`git diff --name-only` contra el upstream, o todos los archivos versionados en el primer push) -> reportar el veredicto. **No escribe el sello ni ejecuta `git push`.**
  - **El sello lo escribe un hook, no el agente.** `.claude/hooks/record-review.sh` (`SubagentStop` con matcher `security-quality-reviewer`) lee desde `stdin` el mensaje final del subagente; si la última línea es `DECISION: APPROVE` y el árbol está limpio, registra el SHA de `HEAD` en `.git/claude-review-approved`; en cualquier otro caso borra el sello. Así quien quiere empujar no es quien se aprueba, y el agente no necesita escribir en `.git` (ruta protegida de Claude Code que pide confirmación en cada escritura). *A confirmar en la Fase 2: los nombres exactos de los campos del payload de `SubagentStop` (`agent_type`, `last_assistant_message`).*
  - `.claude/hooks/pre-push-guard.sh` (`PreToolUse` en `Bash`, ligero y sin Maven, con `timeout` explícito de `30s`):
    1. Hace **fast-exit (`exit 0` en <10 ms)** si el comando no invoca `git push` (parseando `stdin` con `jq` o fallback en `python3`, detectando variantes como `git -C ... push` o comandos encadenados).
    2. Bloquea los intentos de saltarse la barrera nativa: `--no-verify`, `--force` / `-f` y `-c core.hooksPath=...`.
    3. Verifica que `git config core.hooksPath` apunte a `.githooks`, que el working tree esté limpio y que `.git/claude-review-approved` contenga el SHA actual de `HEAD`.
    4. Si algo falla, termina con **`exit 2`** y un mensaje en `stderr` que indica el siguiente paso (por ejemplo, "ejecuta `/pre-push-review`").
  - `.githooks/pre-push` (barrera nativa de Git, no evadible por variantes de CLI) es **el único hook que corre `./scripts/quality-gate.sh`**. Cuando detecta `CLAUDECODE=1` exige además el sello del revisor, de modo que un push del agente escrito de una forma que el parser del `PreToolUse` no reconozca sigue necesitando revisión.
  - `SessionStart` ejecuta `git config core.hooksPath .githooks` para que la barrera nativa quede activa sin pasos manuales.
  - **Resultado:** el gate corre dos veces por push (en el skill y en el `pre-push` nativo), no tres.
- **Alcance real del sello:** un agente decidido podría falsificarlo vía `Bash`. El diseño elimina el camino fácil y accidental; la garantía final sigue siendo el gate determinista del `pre-push` nativo y el CI.

### 2.6 Catálogo Definitivo de Skills (`.claude/skills/`)

Se separan explícitamente las **invariantes estáticas del proyecto** (como el uso seguro de `Commons Text` y el bloqueo `FOR UPDATE` en PostgreSQL, que viven siempre en `CLAUDE.md`, en el checklist de `security-quality-reviewer` y en `scripts/quality-gate.sh`) de los **skills**, que se diseñan como **acciones operativas repetitivas** invocables como comandos `/<verbo-objeto>` con ahorro de tokens:

| Comando / Skill | Cuándo se ejecuta | Flujo operativo que automatiza |
| :--- | :--- | :--- |
| `/implement-endpoint` (`implement-endpoint`) | Al crear o modificar un endpoint REST | Lee las invariantes en `CLAUDE.md` (no las repite, para que el skill sirva en otro microservicio) -> actualiza primero `static/openapi/openapi.yaml` -> DTOs `record` con Bean Validation -> Controller + mapeo RFC 9457 en `GlobalExceptionHandler` -> `@WebMvcTest` -> `./mvnw -B -q spotless:apply test`. |
| `/close-coverage-gaps` (`close-coverage-gaps`) | Cuando JaCoCo baja de 90% o se agrega lógica | Corre tests -> filtra únicamente `target/site/jacoco/jacoco.csv` extrayendo clases con `< 90%` (sin leer HTML pesado) -> implementa los tests unitarios faltantes **con aserciones de comportamiento** -> verifica `jacoco:check`. Tiene prohibido tocar el umbral o las exclusiones del `pom.xml` (el gate lo verifica). |
| `/run-smoke` (`run-smoke`) | Tras cambios en SQL, JPA, concurrencia, OTel o Docker | Ejecuta `docker compose up --build -d --wait` -> corre `docker compose --profile smoke run --rm --build smoke` (endpoints + 20 peticiones concurrentes + trazas en Jaeger) -> si falla, extrae solo las líneas clave del error sin saturar el contexto -> al terminar limpia con `docker compose --profile smoke down -v`. Es un envoltorio delgado de `scripts/smoke-test.sh`, el mismo que usa el CI. |
| `/pre-push-review` (`pre-push-review`) | Antes de cada `git push` | Exige working tree limpio -> corre `./scripts/quality-gate.sh` -> invoca al subagente `security-quality-reviewer` con la lista de archivos cambiados -> reporta el veredicto. No escribe el sello (lo hace el hook `SubagentStop`) ni ejecuta `git push`. |

**Reglas comunes de los skills:**
- Cada `SKILL.md` lleva `name` y una `description` que dice cuándo aplica, para que el modelo lo cargue en el momento correcto.
- Ninguno ejecuta acciones externas ni declara `allowed-tools` que preaprueben `git push`. Los cuatro tienen solo efectos locales, así que el modelo puede invocarlos por su cuenta sin riesgo.
- Si más adelante se agrega un skill con efectos externos (publicar, desplegar), lleva `disable-model-invocation: true`.
- Son envoltorios delgados sobre scripts versionados (`quality-gate.sh`, `smoke-test.sh`): la lógica es reutilizable por personas y por el CI, y el skill solo aporta la parte de criterio (interpretar fallos y corregir).

| Skill | Seguridad | Reusabilidad |
| :--- | :--- | :--- |
| `/implement-endpoint` | Riesgo bajo: edita archivos y corre Maven local | Alta al referenciar `CLAUDE.md` en vez de incrustar reglas del proyecto |
| `/close-coverage-gaps` | El riesgo es la integridad del gate (bajar el umbral, excluir clases, tests vacíos); lo cubren el check del `pom.xml` y el revisor | Alta: aplica a cualquier proyecto Maven con JaCoCo |
| `/run-smoke` | Riesgo bajo: Docker local; limpia contenedores y volúmenes al terminar | Alta: mismo script en host, contenedor y CI |
| `/pre-push-review` | Sin efecto externo y sin autoaprobación: el sello lo pone un hook | Alta: sirve antes de un commit, a media tarea o en un PR, no solo al empujar |

### 2.7 Portabilidad Total ("Cero Java en el Host" para el Evaluador)
- **`Dockerfile` multi-stage con etapa `test`:**
  - `docker compose up --build -d` construye la imagen final usando `-DskipTests -Dspotless.check.skip=true` para levantar rápido y sin fricción en cualquier máquina.
  - `docker build --target test .` permite al evaluador ejecutar `./mvnw -B verify` (Spotless + unitarias + JaCoCo >= 90%) dentro de Docker aunque no tenga JDK 27 ni Maven instalados.
  - La etapa `test` **no es ancestro** de `runtime`: ambas parten de una etapa común con las dependencias descargadas, de modo que `docker compose up --build` nunca ejecuta las pruebas.
  - Imagen runtime `eclipse-temurin:27-jre-alpine` con usuario no-root y `HEALTHCHECK` usando `wget --spider -q` (incluido de fábrica en Alpine).
- **`docker-compose.yml` sin colisiones ni dependencia de SO:**
  - PostgreSQL **no publica el puerto `5432` al host** (solo red interna de Compose) para no chocar con instancias locales del evaluador; puertos de app (`${APP_PORT:-8080}`) y Jaeger (`${JAEGER_UI_PORT:-16686}`) configurables.
  - Servicio `smoke` (`docker compose --profile smoke run --rm --build smoke`) ejecuta las pruebas de humo, concurrencia (20 peticiones paralelas) y verificación de trazas en la API de Jaeger desde dentro de la red Docker (funciona igual en Windows, macOS y Linux) usando un `accountId` único por corrida (`acc-smoke-<timestamp>`).

---

## 3. Estructura Objetivo del Repositorio

> Paquete Java neutro `com.transferlimits` (sin marcas comerciales en un repositorio público) y exclusión local mediante `.git/info/exclude` de los documentos de trabajo, para no publicar sus nombres en el `.gitignore` versionado.

```text
ms-transfer-limits/
├── CLAUDE.md
├── README.md
├── plan.md
├── Dockerfile
├── docker-compose.yml
├── pom.xml
├── mvnw / mvnw.cmd / .mvn/
├── .claude/
│   ├── settings.json
│   ├── skills/
│   │   ├── implement-endpoint/SKILL.md
│   │   ├── close-coverage-gaps/SKILL.md
│   │   ├── run-smoke/SKILL.md
│   │   └── pre-push-review/SKILL.md
│   ├── agents/
│   │   └── security-quality-reviewer.md
│   └── hooks/
│       ├── session-start.sh
│       ├── pre-push-guard.sh
│       ├── record-review.sh
│       └── post-edit-format.sh
├── .githooks/
│   └── pre-push
├── .github/
│   └── workflows/
│       └── ci.yml
├── scripts/
│   ├── quality-gate.sh
│   └── smoke-test.sh
└── src/
    ├── main/
    │   ├── java/com/transferlimits/
    │   │   ├── MsTransferLimitsApplication.java
    │   │   ├── domain/
    │   │   │   ├── model/
    │   │   │   └── exception/
    │   │   ├── application/
    │   │   │   ├── service/
    │   │   │   └── dto/
    │   │   └── infrastructure/
    │   │       ├── config/
    │   │       ├── persistence/
    │   │       └── web/
    │   └── resources/
    │       ├── application.yml
    │       ├── static/openapi/openapi.yaml
    │       └── db/migration/V1__init_schema.sql
    └── test/
        └── java/com/transferlimits/
            ├── domain/
            ├── application/
            └── infrastructure/
```

**Decisión de arquitectura:** capas simples (`web → application → persistence`, todas pueden usar `domain`). El servicio usa los repositorios JPA directamente, sin puertos ni adaptadores. Las reglas de importación están en `CLAUDE.md`, en el skill `/implement-endpoint` y en el checklist del revisor; desde después de la Fase 6, `ArchitectureTest` (ArchUnit) las verifica en el build. `README.md` documenta que la evolución recomendada son puertos y adaptadores.

---

## 4. Fases de Implementación y Presupuesto de 36 Horas

### Línea de Corte (Priorización para 36h)
- **Obligatorio (Core ~24h):** Microservicio completo (Java 27 + Spring Boot 4.2.1 + PostgreSQL 17 + Flyway), concurrencia segura, `Commons Text` endurecido, RFC 9457 total, OpenTelemetry + Jaeger, OpenAPI 3 fuente única, cobertura unitaria >= 90%, harness completo de Claude Code con subagente integrado al gate de push, Docker/Compose portable + smoke test containerizado, CI con validación de contenedores y `README.md` detallado.
- **Opcional (Solo si sobra tiempo tras cerrar Fase 6):** Cabecera `Idempotency-Key` en `POST /transfer-validations`, job manual (`workflow_dispatch`) con Schemathesis o escaneo de imagen. *(Si no se incluyen, quedan documentados en `README.md` como alcance y siguientes pasos).*
  - **Estado:** `Idempotency-Key`, el job manual de Schemathesis y las pruebas de arquitectura con ArchUnit se agregaron después de cerrar la Fase 6. El escaneo de imagen queda como siguiente paso en `README.md`. Las cifras de las fases (21 verificaciones de humo, 96.9% de cobertura) son las del cierre de cada una; las actuales están en `README.md`.

---

### Fase 0 — Prerrequisitos del Entorno e Inicialización (~0.5 h)
**Objetivo:** Asegurar JDK 27 en la máquina de desarrollo e inicializar Git limpio.
- [x] Instalar y activar **JDK 27** (Temurin/OpenJDK 27) en la máquina local y verificar `java -version`.
- [x] Inicializar repositorio Git (`main`) y `.gitignore` (excluyendo `target/`, `.idea/`, `.vscode/`, `.env`, `.claude/settings.local.json`).
- [x] Excluir los documentos de trabajo en `.git/info/exclude`, que es local y no se publica.
- [x] Tener presente que las Fases 1 y 2 escriben en `.mvn/` y `.claude/`, rutas protegidas de Claude Code: pedirán confirmación, así que se ejecutan en sesión atendida.

**Criterio de salida:** `java -version` reporta `27.x` y `git status` no expone documentos de trabajo.

---

### Fase 1 — Esqueleto Ejecutable, Contenedores Base y `quality-gate.sh` (~3 h)
**Objetivo:** Tener un proyecto compilable y containerizado antes de conectar los hooks para poder verificar `exit 0` y `exit 2` de inmediato.
- [x] Crear Maven Wrapper (`./mvnw`) y `pom.xml` con:
  - `spring-boot-starter-parent:4.2.1` y `<java.version>27</java.version>`.
  - `spring-boot-starter-webmvc`, `spring-boot-starter-data-jpa`, `spring-boot-starter-flyway`, `spring-boot-starter-validation`, `spring-boot-starter-actuator`, `spring-boot-starter-opentelemetry` (ya trae `micrometer-tracing-bridge-otel` y `opentelemetry-exporter-otlp`; no se declaran aparte).
  - `flyway-database-postgresql`, `postgresql`, `commons-text:1.15.0`, `springdoc-openapi-starter-webmvc-ui:3.3.1`.
  - Test: `spring-boot-starter-webmvc-test` y Mockito con `-javaagent` usando `@{argLine}` en `maven-surefire-plugin` para preservar el agente de JaCoCo.
  - `spotless-maven-plugin` ligado a `verify` con versión fija verificada de `google-java-format` compatible con JDK 27.
  - `jacoco-maven-plugin:0.8.16` validando `INSTRUCTION >= 0.90` y `LINE >= 0.90` en `verify` (excluyendo solo `MsTransferLimitsApplication.class`).
  - `maven-enforcer-plugin` exigiendo Java `[27,)` y prohibiendo `commons-text:(,1.15.0)`.
  - Perfil `security-scan` **inactivo por defecto** con `dependency-check-maven` en versión fija, como única vía para encender el escaneo de dependencias.
- [x] Crear `MsTransferLimitsApplication`, `V1__init_schema.sql` inicial y `application.yml` (PostgreSQL, Flyway, ProblemDetails, OTLP endpoint, `traceId` en logs, Actuator health, `spring.jpa.open-in-view=false` y `spring.jpa.hibernate.ddl-auto=validate` para que un desfase entre entidades y esquema falle al arrancar, ya que no hay pruebas de integración).
- [x] Colocar un `openapi.yaml` mínimo en `static/openapi/` y configurar `springdoc.swagger-ui.url=/openapi/openapi.yaml`, para confirmar desde el esqueleto que Swagger UI muestra el YAML estático.
- [x] Crear `Dockerfile` multi-stage (`test` stage para `docker build --target test .` y `runtime` stage rápido con `-DskipTests` sobre `eclipse-temurin:27-jre-alpine` no-root + `HEALTHCHECK` con `wget`; `test` no es ancestro de `runtime`).
- [x] Crear `docker-compose.yml` (`postgres:17-alpine` sin puerto `5432` en host, `jaeger`, `ms-transfer-limits` y perfil `smoke`).
- [x] Crear `scripts/quality-gate.sh` (checks estáticos de seguridad + `./mvnw -B -q verify` en una sola corrida).

**Criterio de salida:** `./scripts/quality-gate.sh`, `docker build --target test .` y `docker compose up --build -d` con `/actuator/health` en `200 UP` funcionan al 100%, y `/swagger-ui.html` muestra el YAML estático.

---

### Fase 2 — Harness de Claude Code sobre el Esqueleto (~3.5 h)
**Objetivo:** Blindar el repositorio con `CLAUDE.md`, skills, subagente y hooks verificados antes de implementar el dominio.
- [x] Escribir `CLAUDE.md` conciso (arquitectura, comandos silenciosos, invariantes permanentes de `Commons Text` seguro y concurrencia PostgreSQL, diferencias de Spring Boot 4 frente a Boot 3 que el modelo tiende a errar —starters modulares, Jackson 3, paquetes de test, confirmadas al crear el esqueleto— y flujo obligatorio: `/pre-push-review` antes de cada `git push`).
- [x] Crear los 4 skills operativos e imperativos en `.claude/skills/` (cada uno con `name`, `description` que indique cuándo aplica y sin `allowed-tools` que preaprueben `git push`):
  - [x] `implement-endpoint/SKILL.md`
  - [x] `close-coverage-gaps/SKILL.md`
  - [x] `run-smoke/SKILL.md`
  - [x] `pre-push-review/SKILL.md` (revisa y reporta; no escribe el sello ni ejecuta `git push`)
- [x] Crear subagente read-only `.claude/agents/security-quality-reviewer.md` (`tools: Read, Grep, Glob`, recibe la lista de archivos cambiados en el prompt, checklist Text4Shell / concurrencia / RFC 9457 / cobertura y tests con aserciones / secretos, y última línea de formato fijo `DECISION: APPROVE` o `DECISION: BLOCK`).
- [x] Crear hooks ejecutables (`chmod +x`):
  - [x] `.claude/hooks/session-start.sh`: activa `git config core.hooksPath .githooks`.
  - [x] `.claude/hooks/post-edit-format.sh`: formatea únicamente el archivo `.java` recién editado (`-DspotlessFiles=...`), ignorando otros tipos de archivo.
  - [x] `.claude/hooks/record-review.sh` (`SubagentStop`, matcher `security-quality-reviewer`): escribe el SHA de `HEAD` en `.git/claude-review-approved` solo si la última línea del subagente es `DECISION: APPROVE` y el árbol está limpio; en otro caso borra el sello. Confirmar primero los campos reales del payload imprimiéndolo a un log.
  - [x] `.claude/hooks/pre-push-guard.sh` (`PreToolUse`, sin Maven): fast-exit si no es `git push`; bloquea `--no-verify`, `--force` / `-f` y `-c core.hooksPath=...`; exige `core.hooksPath` activo, árbol limpio y sello del revisor para `HEAD`; bloquea con **`exit 2`** y un mensaje en `stderr` que indica el siguiente paso.
  - [x] `.githooks/pre-push`: barrera nativa de Git y único hook que ejecuta `./scripts/quality-gate.sh`; con `CLAUDECODE=1` exige además el sello del revisor.
- [x] Configurar `.claude/settings.json`: `permissions` (`ask` para `Bash(git push *)`; `deny` para las variantes con `--no-verify` y `--force`), `SessionStart`, `PreToolUse` con `timeout: 30`, `PostToolUse` y `SubagentStop` con matcher `security-quality-reviewer`.

**Criterio de salida:** Evidencia registrada de cuatro casos: (1) `pre-push-guard.sh` devuelve `exit 2` sin sello del revisor; (2) devuelve `exit 2` ante `--no-verify`; (3) `.githooks/pre-push` rechaza el push con un fallo de formato; (4) tras `/pre-push-review` con `DECISION: APPROVE`, el sello aparece y el push pasa.

**Estado al cerrar la fase:**
- Casos 1 y 2 comprobados. El caso 1 ocurrió además en vivo: el hook `PreToolUse` bloqueó un comando de prueba de la propia sesión porque contenía un `git push` sin aprobación.
- Caso 3 comprobado invocando `.githooks/pre-push` directamente en un clon desechable, sin ejecutar ningún push.
- Caso 4 comprobado con el subagente real, hasta antes del push: `/pre-push-review` terminó en `DECISION: APPROVE` y el hook `SubagentStop` escribió el sello para `HEAD`. El payload real trae `agent_type` y `last_assistant_message`, los dos campos que el hook usa.
- Esa primera revisión dejó ocho hallazgos LOW. Se corrigieron los cinco del harness y del contrato: el `pre-push` nativo ahora valida las refs que Git le pasa y solo deja empujar `HEAD`; el guard bloquea alias de git que escondan un push; el sello se borra si el payload no identifica al agente; el gate exige los dos ajustes de `StringSubstitutor` y prohíbe sus métodos estáticos; y el esquema `Health` del contrato documenta `components`.
- El guard quedó más estricto que lo planeado: también bloquea `--force-with-lease`, refspecs con `+`, abreviaturas como `--no-veri` y cualquier cambio de `core.hooksPath`.

---

### Fase 3 — CI con "Clean Clone" Automatizado (~1.5 h)
**Objetivo:** Validar cada push en un entorno limpio Ubuntu idéntico al de un evaluador externo.
- [x] Crear `.github/workflows/ci.yml` con:
  1. `quality-gate`: instala Corretto 27 y corre `./scripts/quality-gate.sh`.
  2. `docker-clean-clone`: ejecuta `docker build --target test .`, levanta `docker compose up --build -d --wait` y corre `docker compose --profile smoke run --rm --build smoke`.

**Criterio de salida:** Primer push del esqueleto validado en verde en GitHub Actions.

**Estado:** repositorio creado y primer push hecho. En la primera corrida pasó `docker-clean-clone`; `quality-gate` falló antes de ejecutar el gate porque `api.adoptium.net` estaba fuera de servicio y no se pudo instalar el JDK. Por eso ese job instala ahora Corretto 27; el de Docker sigue con Temurin. Con ese cambio, los dos jobs pasaron en `280e159`.

---

### Fase 4 — Contrato OpenAPI 3, Dominio, Concurrencia y RFC 9457 (~8 h)
**Objetivo:** Implementar el 100% de las capacidades funcionales siguiendo los skills del harness.
- [x] Definir contrato único `src/main/resources/static/openapi/openapi.yaml` (4 endpoints, esquemas monetarios, códigos `200`/`400`/`404`/`405`/`415`/`422`/`503`/`500`, con los de error en `application/problem+json`), sustituyendo el YAML mínimo de la Fase 1 que Swagger UI ya muestra.
- [x] Implementar dominio y `RejectionMessageFormatter` (`commons-text 1.15.0` con `setDisableSubstitutionInValues(true)`, `setEnableUndefinedVariableException(true)` y `setEnableSubstitutionInVariables(false)`).
- [x] Implementar capa de persistencia PostgreSQL:
  - `V1__init_schema.sql` definitiva con `NUMERIC(19, 2)`, constraints `CHECK` y `UNIQUE`.
  - Repositorio de límites con `@Lock(LockModeType.PESSIMISTIC_WRITE)` y upsert nativo `ON CONFLICT (account_id, channel_id) DO UPDATE`.
  - Repositorio de consumo diario con `INSERT ... ON CONFLICT DO NOTHING` y consulta `LEFT JOIN` por `usage_date` en el `ON`.
- [x] Implementar `TransferLimitService` (`Clock` en `America/Mexico_City`, spans explícitos OpenTelemetry con atributos `channel`, `decision`, `rejection_reason` sin PII sensible).
- [x] Implementar `TransferLimitController` y `GlobalExceptionHandler extends ResponseEntityExceptionHandler` garantizando `application/problem+json` con `traceId` en errores de negocio y del framework (`400`, `404`, `405`, `415`, `422`, `503` con `Retry-After`, `500`).

**Criterio de salida:** Los 4 endpoints cumplen exactamente `openapi.yaml` y exportan spans a Jaeger.

**Estado al cerrar la fase:**
- El `lock_timeout` se fija en cada conexión (`connection-init-sql`) y no con un `@QueryHints`, porque el upsert del `PUT` es SQL nativo y también espera por el bloqueo. Comprobado reteniendo la fila desde `psql`: `POST` y `PUT` responden `503` con `Retry-After` a los 5 s.
- PostgreSQL cuenta el `lock_timeout` por cada espera, no por petición. Una petición formada detrás de otra puede encadenar dos esperas: en la prueba, un `PUT` esperó 7.5 s y terminó en `200`.

---

### Fase 5 — Pruebas Unitarias (>= 90%) y Smoke Test de Concurrencia + Trazas (~5 h)
**Objetivo:** Alcanzar >= 90% de cobertura unitaria real y certificar concurrencia + observabilidad en Docker.
- [x] Completar suite unitaria pura (`*Test.java`, sin DB ni H2):
  - `RejectionMessageFormatterTest`: plantillas por operación y diario, **test diferencial con `${dailyLimit}` en `accountId`** (que fallaría sin `setDisableSubstitutionInValues(true)`), test de variable indefinida y payloads `${script:...}`, `${env:...}`, `${url:...}`, `${dns:...}`.
  - `TransferLimitServiceTest`: fronteras exactas (`==`), rechazos sin mutar consumo, cambio de día con `Clock` fijo, baja de `dailyLimit` por debajo de lo consumido (`remainingDailyLimit == 0.00`), orden de bloqueo y manejo de `LockTimeout`.
  - `TransferLimitControllerTest` (`@WebMvcTest`): validación de `accountId` regex, montos con `<= 0` o `> 2` decimales, canal inválido, JSON corrupto, `405`, `415`, `404`, `422`, `503` con `Retry-After` y `200` contra RFC 9457.
- [x] Completar `scripts/smoke-test.sh` (ejecutable tanto en host como vía `docker compose --profile smoke run --rm --build smoke`):
  - Genera `accountId` único por ejecución (`acc-smoke-<timestamp>`).
  - Verifica `/actuator/health`, `PUT`, `GET`, `POST` aprobado (`200`), `POST` rechazado (`422` RFC 9457 + mensaje Commons Text), `404` y `400` RFC 9457, y que `/openapi/openapi.yaml` y `/swagger-ui/index.html` respondan. Estos pasos sirven además de calentamiento de la JVM antes de la ráfaga.
  - **Prueba de concurrencia real:** lanza 20 peticiones paralelas de `1000.00` contra `dailyLimit = 5000.00` en cuenta recién creada -> verifica exactamente **5 respuestas `200`**, **15 respuestas `422`**, ningún `503` y `dailyConsumed == 5000.00`. Si aparece un `503`, el script lo reporta como timeout de lock, distinto de una violación del límite.
  - **Verificación real de OpenTelemetry:** consulta la API v3 de Jaeger 2.x (`http://jaeger:16686/api/v3/traces?query.service_name=ms-transfer-limits`, con rango de tiempo) y valida que existan spans registrados. La antigua `/api/traces` ya no existe en Jaeger 2.23.

**Criterio de salida:** `./scripts/quality-gate.sh` pasa con JaCoCo >= 90% y `docker compose --profile smoke run --rm --build smoke` pasa al 100% en ejecuciones consecutivas.

**Estado:** smoke test con 21 verificaciones en verde en dos corridas seguidas sobre la misma base, y cobertura del 96.9% en instrucciones. El timeout del bloqueo no está en el smoke test: necesita acceso a PostgreSQL y se comprobó a mano.

---

### Fase 6 — `README.md`, Evidencia del Harness y Entrega (~3.5 h)
**Objetivo:** Documentar con claridad ejecutiva y validar la experiencia exacta del evaluador.
- [x] Completar `README.md` (ya existe con el arranque rápido y la sección de arquitectura) incluyendo:
  1. **Ejecución rápida** (`docker compose up --build -d` + `docker compose --profile smoke run --rm --build smoke`, y comando `docker build --target test .` para correr pruebas unitarias sin JDK local; prerrequisito JDK 27 documentado para desarrollo en host).
  2. **Agente utilizado y estrategia paso a paso** (construcción del esqueleto, harness-first antes del dominio, ciclo guiado por skills, revisión con subagente y control de consumo de tokens).
  3. **Arquitectura del Harness** (`CLAUDE.md` para invariantes permanentes, `settings.json`, los 4 skills operativos `/implement-endpoint`, `/close-coverage-gaps`, `/run-smoke` y `/pre-push-review`, subagente `security-quality-reviewer`, y hooks: `PreToolUse` que bloquea con `exit 2`, `SubagentStop` que sella la aprobación y `pre-push` nativo que corre el gate; con evidencia real de bloqueo y la explicación de por qué la revisión va separada del `git push`).
  4. **Decisiones de Ingeniería (ADRs integrados)** y **Supuestos**: `Commons Text` con `setDisableSubstitutionInValues(true)`, omisión explícita de ITs en Maven y de escaneo de dependencias según enunciado, concurrencia en PostgreSQL con `FOR UPDATE` + `lock_timeout`, semántica `422` RFC 9457, normalización `{accoundId}` -> `{accountId}` y límites conocidos.
  5. **Ejemplos `curl`** de los 4 endpoints, respuesta RFC 9457 y consulta de trazas en Jaeger.
- [x] Ejecutar validación final en un directorio limpio (`/tmp/clean-clone-check`):
  - Clonar desde GitHub, correr `docker build --target test .`, `docker compose up --build -d --wait` y `docker compose --profile smoke run --rm --build smoke` (dos veces seguidas para confirmar idempotencia del smoke test).
  - Verificar que no existan rutas locales absolutas (`/<home>/...`), documentos de trabajo ni secretos en el historial de Git.

**Estado:** validado con un clon de GitHub en un directorio nuevo: pruebas en Docker, arranque y dos smoke tests seguidos con 21 de 21. El historial no contiene secretos, rutas locales ni documentos de trabajo. El CI pasa completo.

---

## 5. Checklist Final antes de Compartir el Link

- [x] `git status` e historial de commits por fase limpios; documentos de trabajo fuera del repositorio.
- [x] Java 27 + Spring Boot 4.2.1 con `./mvnw` funcional y `docker build --target test .` pasando sin exigir Java en el host.
- [x] Google Java Style verificado por Spotless (versión fija de `google-java-format`) dentro de `./mvnw verify`.
- [x] `Apache Commons Text` 1.15.0 con `setDisableSubstitutionInValues(true)` + test diferencial con `${dailyLimit}`.
- [x] Pruebas de integración en Maven omitidas y escaneo de dependencias desactivado (perfil `security-scan` inactivo por defecto) según instrucción explícita, documentado en `README.md`.
- [x] Errores de negocio y de framework en RFC 9457 (`application/problem+json`) con `traceId`.
- [x] Trazas OpenTelemetry verificadas automáticamente contra la API de Jaeger en el smoke test.
- [x] Concurrencia de 20 peticiones paralelas validada contra PostgreSQL 17 real sin exceder el límite diario.
- [x] Cobertura unitaria JaCoCo `0.8.16` >= 90% validada en `verify`.
- [x] Contrato OpenAPI 3 único servido en Swagger UI (`/swagger-ui.html`).
- [x] `CLAUDE.md`, `.claude/settings.json`, los 4 skills, subagente read-only y hooks (`PreToolUse` con `exit 2`, `SubagentStop` que escribe el sello y `pre-push` nativo con el gate) probados y con evidencia en `README.md`.
- [x] `git push` fuera de los skills y en `permissions.ask`; el sello de revisión lo escribe un hook, no el agente.
- [x] GitHub Actions en verde ejecutando quality gate + smoke test sobre Docker Compose.
