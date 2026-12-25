# MS-TRANSFER-LIMITS

Microservicio que decide si una transferencia puede hacerse según los límites de una cuenta, registra el consumo del límite diario por canal y rechaza lo que lo exceda. El plan por fases está en `plan.md`.

## Stack

Java 27 · Spring Boot 4.2.1 · Maven (siempre `./mvnw`) · PostgreSQL 17 con Flyway · Apache Commons Text 1.15.0 · OpenTelemetry con Jaeger · OpenAPI 3 como YAML estático.

## Comandos

| Para | Comando |
| :--- | :--- |
| Gate completo (formato, pruebas, cobertura) | `./scripts/quality-gate.sh` |
| Pruebas mientras desarrollas | `./mvnw -B -q test` |
| Aplicar Google Java Style | `./mvnw -B -q spotless:apply` |
| Levantar el servicio | `docker compose up --build -d --wait` |
| Pruebas de humo | `docker compose --profile smoke run --rm --build smoke` |
| Apagar y borrar datos | `docker compose --profile smoke down -v` |
| Gate sin JDK local | `docker build --target test .` |

Usa siempre `-B -q` con Maven: la salida completa no aporta y consume contexto. Requiere JDK 27; el Enforcer falla con un mensaje claro si no lo encuentra.

## Arquitectura

```
com.transferlimits
├── domain/          modelo y excepciones; sin Spring ni JPA
├── application/     service/ (casos de uso, transacciones) y dto/ (records de la API)
└── infrastructure/  config/, persistence/ (entidades y repositorios JPA), web/ (controladores y errores)
```

Es una arquitectura por capas simples: `web → application → persistence`, y todas pueden usar `domain`. El servicio usa los repositorios JPA directamente; no hay puertos ni adaptadores. `ArchitectureTest` (ArchUnit) verifica en el build las dependencias de la tabla. La evolución recomendada (puertos y adaptadores) está explicada en `README.md`.

| Paquete | Qué contiene | Puede importar | No puede importar |
| :--- | :--- | :--- | :--- |
| `domain` | Enums, tipos de valor, excepciones de negocio | Solo el JDK | Spring, JPA y cualquier otro paquete del proyecto |
| `application.dto` | Records de request y response | `domain`, Bean Validation | `infrastructure` |
| `application.service` | Casos de uso y transacciones | `domain`, `application.dto`, `infrastructure.persistence` | `infrastructure.web` |
| `infrastructure.persistence` | Entidades JPA y repositorios | `domain` | `application`, `infrastructure.web` |
| `infrastructure.web` | Controladores y manejo de errores | `application`, `domain` | `infrastructure.persistence` |
| `infrastructure.config` | Beans de configuración | Lo que necesite configurar | — |

Reglas que acompañan a la tabla:

- Los controladores no contienen reglas de negocio y nunca llaman a un repositorio: reciben, validan la forma, delegan en un servicio y devuelven su resultado.
- `@Transactional` va solo en los servicios.
- Las entidades JPA no salen de `application.service`: el servicio las convierte a records de `application.dto`. Ninguna entidad aparece en una respuesta de la API.
- Las excepciones de negocio se definen en `domain` y se traducen a HTTP únicamente en `infrastructure.web`.
- Una clase nueva va en el paquete que le corresponde según la tabla. Si no encaja en ninguno, detente y pregúntalo antes de crear un paquete nuevo.

## Invariantes

Estas reglas no se negocian. Si una tarea parece exigir romper alguna, detente y pregúntalo.

**Dinero**
- Montos en `BigDecimal`, columna `NUMERIC(19,2)`, exactamente 2 decimales y mayores o iguales a `0.01`. Nunca `double` ni `float`.
- Se comparan con `compareTo`, no con `equals` (`1.0` y `1.00` no son `equals`).

**Reglas de negocio**
- Una transferencia se aprueba solo si `amount <= perOperationLimit` y `consumed + amount <= dailyLimit`. La igualdad exacta aprueba.
- Un rechazo no consume límite.
- El día operativo se obtiene del `Clock` inyectado (`America/Mexico_City`). Nunca `LocalDate.now()` sin reloj.
- `accountId` cumple `^[A-Za-z0-9_-]{1,64}$`. Canales: `MOBILE_APP`, `WEB`, `BRANCH`.

**Concurrencia**
- Validar y consumir ocurre en una sola transacción que toma `SELECT ... FOR UPDATE` sobre la fila de `account_channel_limits` de esa cuenta y canal. Ese bloqueo serializa todo lo demás.
- Antes de leer el consumo se asegura la fila del día con `INSERT ... ON CONFLICT DO NOTHING`.
- El `PUT` de límites es un upsert (`ON CONFLICT DO UPDATE`).
- `lock_timeout` de 5 s; al vencer se responde `503` con `Retry-After`.
- Nada de caché en memoria del consumo ni de leer y escribir fuera del bloqueo.

**Apache Commons Text**
- Solo `new StringSubstitutor(map)` con `setDisableSubstitutionInValues(true)` y `setEnableUndefinedVariableException(true)`.
- Prohibidos `StringSubstitutor.createInterpolator()` y `StringLookupFactory`.
- A las plantillas no entra texto libre: solo `accountId` validado, el enum de canal y montos.

**Errores**
- Todo error responde `application/problem+json` (RFC 9457) con `type`, `title`, `status`, `detail`, `instance` y `traceId`, incluidos los que lanza el framework.
- Rechazo por límite: `422`. Sin límites configurados: `404`. Entrada inválida: `400`.

**Contrato**
- `src/main/resources/static/openapi/openapi.yaml` es la única fuente del contrato y se edita antes que el código. Los controladores no llevan anotaciones OpenAPI.

**Pruebas y build**
- Solo pruebas unitarias en Maven: sin base de datos, sin Testcontainers, sin H2. Lo que necesita PostgreSQL real se verifica con el smoke test.
- Cobertura mínima del 90% en instrucciones y líneas. No se baja el umbral ni se agregan exclusiones.
- El escaneo de dependencias está desactivado por defecto (perfil `security-scan`). No lo actives en el build normal ni en el CI.

## Spring Boot 4: diferencias con Boot 3

Verificadas contra los artefactos de 4.2.1. Es fácil escribir por costumbre la forma antigua.

- Starters modulares: `spring-boot-starter-webmvc` (no `-web`), `spring-boot-starter-flyway`, `spring-boot-starter-webmvc-test`.
- `@WebMvcTest` y `@AutoConfigureMockMvc` viven en `org.springframework.boot.webmvc.test.autoconfigure`.
- `@MockBean` y `@SpyBean` ya no existen. Usa `@MockitoBean` de `org.springframework.test.context.bean.override.mockito`.
- Jackson 3: paquete `tools.jackson.databind` (`ObjectMapper`, `JsonMapper`), no `com.fasterxml.jackson.databind`.
- Trazas OTLP: `management.opentelemetry.tracing.export.otlp.endpoint`. `management.otlp.tracing.endpoint` está obsoleta.
- `spring-boot-starter-opentelemetry` ya incluye el bridge de Micrometer y el exportador OTLP.
- Versiones que gestiona Boot: Spring Framework 7.1, Hibernate 7.4, JUnit 6, Flyway 12.

## Otras cosas que no son obvias

- No pongas `springdoc.api-docs.enabled=false`: en springdoc ese interruptor también apaga Swagger UI.
- Jaeger 2.x se consulta por `/api/v3/traces`; la antigua `/api/traces` ya no existe.
- Mockito se carga como agente Java en Surefire (`@{argLine}` en el `pom.xml`). No quites ese argumento.
- Cambiar una migración Flyway ya aplicada rompe el arranque por checksum. En desarrollo: `docker compose --profile smoke down -v`.
- La imagen de build es Alpine porque el wrapper de Maven verifica el checksum del `.zip` y necesita `unzip`.

## Flujo de trabajo

1. Para un endpoint nuevo o modificado, sigue `/implement-endpoint`.
2. Si baja la cobertura, `/close-coverage-gaps`.
3. Si tocaste SQL, JPA, concurrencia, trazas o Docker, `/run-smoke`.
4. Haz commits pequeños, en español y con prefijo convencional (`feat:`, `fix:`, `test:`, `build:`, `docs:`, `chore:`).
5. **Antes de cada `git push`, ejecuta `/pre-push-review`.** El push solo pasa con el árbol limpio y la aprobación del revisor para el commit actual.

## El harness

| Pieza | Qué hace |
| :--- | :--- |
| `scripts/quality-gate.sh` | Checks estáticos y `./mvnw verify`. Lo usan el skill, el `pre-push` y el CI |
| `.githooks/pre-push` | Barrera nativa de Git. Único hook que corre el gate |
| `.claude/hooks/pre-push-guard.sh` | `PreToolUse`: bloquea `--no-verify`, pushes forzados y pushes sin aprobación |
| `.claude/hooks/record-review.sh` | `SubagentStop`: escribe el sello cuando el revisor aprueba |
| `.claude/hooks/post-edit-format.sh` | `PostToolUse`: aplica Google Java Style al archivo editado |
| `.claude/hooks/session-start.sh` | `SessionStart`: activa `core.hooksPath=.githooks` |
| `.claude/agents/security-quality-reviewer.md` | Revisor de solo lectura que emite `DECISION: APPROVE` o `BLOCK` |

Reglas del harness:

- Nunca uses `--no-verify`, `--force`, alias de git para empujar, ni cambies `core.hooksPath`.
- Solo se empuja `HEAD` de la rama actual: el `pre-push` rechaza otras ramas, otros commits y borrados remotos.
- No escribas `.git/claude-review-approved` a mano: lo escribe el hook.
- No debilites los hooks, el gate ni el umbral de cobertura para que algo pase. Si una barrera estorba, repórtalo.
