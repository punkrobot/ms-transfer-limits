# MS-TRANSFER-LIMITS

Microservicio que decide si una transferencia puede hacerse según los límites de una cuenta: un límite por operación y un límite diario por canal (app móvil, web y sucursal). Registra el consumo del día y rechaza lo que lo exceda.

## Cómo ejecutarlo

Solo hace falta Docker. No se necesita JDK ni Maven en la máquina.

```bash
docker compose up --build -d --wait                      # servicio, PostgreSQL y Jaeger
docker compose --profile smoke run --rm --build smoke    # pruebas de humo
docker compose --profile smoke down -v                   # apagar y borrar datos
```

| Qué | Dónde |
| :--- | :--- |
| Salud del servicio | http://localhost:8080/actuator/health |
| Swagger UI | http://localhost:8080/swagger-ui/index.html |
| Contrato OpenAPI | http://localhost:8080/openapi/openapi.yaml |
| Trazas en Jaeger | http://localhost:16686 |

Para correr pruebas, formato y cobertura sin JDK local: `docker build --target test .`

Con JDK 27 instalado: `./scripts/quality-gate.sh`

Para comparar el servicio levantado con su contrato: `docker compose --profile contract run --rm contract`. Usa Schemathesis, que genera cientos de peticiones a partir de `openapi.yaml` y valida cada respuesta. En GitHub es el workflow manual **Contrato**.

## Uso de la API

El contrato completo está en Swagger UI. Estos ejemplos se ejecutaron contra el servicio levantado con Docker Compose.

**1. Configurar los límites de un canal** (`MOBILE_APP`, `WEB` o `BRANCH`). Crea o reemplaza:

```bash
curl -X PUT localhost:8080/api/v1/accounts/acc-123/limits/WEB \
  -H 'Content-Type: application/json' \
  -d '{"dailyLimit": 5000.00, "perOperationLimit": 1000.00}'
```

```json
{"channelId":"WEB","dailyLimit":5000.00,"perOperationLimit":1000.00,"dailyConsumed":0.00,"remainingDailyLimit":5000.00}
```

**2. Validar una transferencia.** Si se aprueba, responde `200` y el consumo queda registrado:

```bash
curl -X POST localhost:8080/api/v1/accounts/acc-123/transfer-validations \
  -H 'Content-Type: application/json' \
  -d '{"channelId": "WEB", "amount": 1000.00}'
```

```json
{"status":"APPROVED","accountId":"acc-123","channelId":"WEB","requestedAmount":1000.00,"dailyLimit":5000.00,"perOperationLimit":1000.00,"dailyConsumedAfter":1000.00,"remainingDailyLimit":4000.00,"evaluatedAt":"2026-12-24T19:59:32.685275-06:00"}
```

Para poder reintentar sin duplicar el consumo, agrega `-H 'Idempotency-Key: <valor único por transferencia>'`, por ejemplo un UUID. Repetir la petición con la misma clave devuelve la aprobación original.

**3. Una transferencia que excede un límite.** El mismo `curl` con `"amount": 1000.01` responde `422` con `Content-Type: application/problem+json` y no consume nada:

```json
{
  "type": "urn:transfer-limits:problem:limit-exceeded",
  "title": "Unprocessable Content",
  "status": 422,
  "detail": "La transferencia de 1000.01 MXN por el canal WEB de la cuenta acc-123 excede el límite por operación de 1000.00 MXN.",
  "instance": "/api/v1/accounts/acc-123/transfer-validations",
  "errorCode": "LIMIT_EXCEEDED",
  "rejectionReason": "PER_OPERATION_LIMIT_EXCEEDED",
  "limitContext": {
    "channelId": "WEB",
    "requestedAmount": 1000.01,
    "dailyLimit": 5000.00,
    "perOperationLimit": 1000.00,
    "dailyConsumed": 1000.00,
    "remainingDailyLimit": 4000.00
  },
  "traceId": "16e4bf4a4fb8ec9655bfd9520817d4b6",
  "timestamp": "2026-12-24T19:59:32.732837847-06:00"
}
```

**4. Consultar límites y consumo del día:**

```bash
curl localhost:8080/api/v1/accounts/acc-123/limits
```

```json
{"accountId":"acc-123","businessDate":"2026-12-24","limits":[{"channelId":"WEB","dailyLimit":5000.00,"perOperationLimit":1000.00,"dailyConsumed":1000.00,"remainingDailyLimit":4000.00}]}
```

**5. Salud del servicio y de la base de datos:** `curl localhost:8080/actuator/health`

### Del error a su traza

Todo error de la API trae un `traceId`. Con él se abre la traza en `http://localhost:16686/trace/<traceId>`. El span `transfer.validation` lleva el canal (`channel`), la decisión (`decision`) y el motivo (`rejection_reason`), sin el número de cuenta ni el monto.

Se registran todas las trazas. Para reducirlas, define `TRACING_SAMPLING_PROBABILITY` entre `0.0` y `1.0`; un error sin muestrear conserva su `traceId`, pero no aparece en Jaeger.

### Códigos de respuesta

| Código | Cuándo |
| :--- | :--- |
| `200` | Consulta, límites guardados o transferencia aprobada |
| `400` | Campo, canal, cuenta o JSON inválido; límite por operación mayor que el diario |
| `404` | La cuenta o el canal no tiene límites, o la ruta no existe |
| `405`, `415` | Método o tipo de contenido no soportado |
| `409` | La `Idempotency-Key` ya se usó en la cuenta con otro canal o monto |
| `422` | La transferencia excede un límite |
| `503` | No se obtuvo a tiempo el bloqueo o la base, o se perdió la conexión antes de confirmar; incluye `Retry-After` y se puede reintentar |
| `500` | Error inesperado, sin detalles internos. Incluye perder la conexión durante el `COMMIT`: no se sabe si el consumo quedó registrado, así que solo es seguro reintentar con la misma `Idempotency-Key` |

## Reglas y supuestos

**Reglas de negocio**

- Una transferencia se aprueba solo si no excede el límite por operación y, sumada al consumo del día, no excede el diario. La igualdad exacta aprueba.
- Un rechazo no consume límite.
- Con `Idempotency-Key`, repetir una transferencia aprobada devuelve la respuesta original, aunque ya sea otro día o hayan cambiado los límites. Un rechazo no se guarda: al repetirlo se evalúa de nuevo.
- Si un `PUT` baja el límite diario por debajo de lo ya consumido, el consumo se conserva, el disponible es `0.00` y las transferencias de ese día se rechazan.

**Supuestos**

- El límite por operación se configura por cuenta y canal, y no puede ser mayor que el diario.
- Hay una sola moneda, MXN. Los montos van de `0.01` en adelante, con 2 decimales como máximo.
- El día operativo se corta a medianoche de `America/Mexico_City`. No hay un proceso que reinicie el consumo: cada día tiene su propia fila.
- El enunciado escribe el parámetro como `{accoundId}`. Se tomó como errata y se usa `{accountId}`; la URL que ve el cliente es la misma.
- **El servicio no autentica ni autoriza.** Quien lo alcance puede consultar y cambiar los límites de cualquier cuenta. Se asume que eso lo resuelve un componente anterior, como un API gateway. Docker Compose solo publica el puerto en `127.0.0.1`; no lo expongas sin esa protección.

## Arquitectura

El servicio usa **capas simples**. Las dependencias van en un solo sentido y todas las capas pueden usar el dominio:

```
infrastructure.web  →  application.service  →  infrastructure.persistence
                              ↓
                           domain
```

| Paquete | Qué contiene | No puede importar |
| :--- | :--- | :--- |
| `domain` | Enums, tipos de valor y excepciones de negocio | Spring, JPA ni otros paquetes del proyecto |
| `application.dto` | Records de request y response | `infrastructure` |
| `application.service` | Casos de uso y transacciones | `infrastructure.web` |
| `infrastructure.persistence` | Entidades JPA y repositorios | `application`, `infrastructure.web` |
| `infrastructure.web` | Controladores y manejo de errores | `infrastructure.persistence` |

Reglas que acompañan a la tabla:

- Un controlador no contiene reglas de negocio ni llama a un repositorio.
- `@Transactional` va solo en los servicios.
- Ninguna entidad JPA sale del servicio: la API responde con records de `application.dto`.
- Las excepciones de negocio se definen en `domain` y se traducen a HTTP solo en `infrastructure.web`.

### Por qué capas simples

El servicio tiene un solo agregado, tres operaciones y una sola base de datos. Con puertos y adaptadores, cada operación de persistencia necesitaría una interfaz, un adaptador y una conversión entre entidad y modelo de dominio, para una única implementación. En este alcance eso es código que no cambia ningún comportamiento.

El costo que se acepta es que `application.service` depende de Spring Data y de las entidades JPA. El dominio sí queda libre de frameworks.

### Cómo se cuidan estas reglas hoy

Por convención, en tres lugares:

- `CLAUDE.md`, que el agente carga en cada sesión.
- El skill `/implement-endpoint`, que trae la tabla y pide contrastar los `import` de cada clase antes de terminar.
- El subagente `security-quality-reviewer`, que revisa los `import` antes de cada push y bloquea si alguno rompe las capas.

Los tres son instrucciones a un modelo: reducen el error, pero no lo impiden. **Ninguna barrera determinista verifica la arquitectura.** El build no falla si un controlador importa un repositorio.

### Evolución recomendada: puertos y ArchUnit

Para un servicio que vaya a crecer, lo recomendado es dar dos pasos.

**1. Puertos y adaptadores.** El servicio deja de conocer JPA:

- Una interfaz en `application.port` declara lo que el caso de uso necesita, en términos del dominio. Por ejemplo, tomar el límite de una cuenta y canal con bloqueo, y registrar un consumo.
- Un adaptador en `infrastructure.persistence` la implementa con los repositorios JPA y convierte entre entidades y modelo de dominio.
- `application` ya no importa nada de `infrastructure`. Las entidades JPA no salen de `infrastructure.persistence`.

Con eso el servicio se prueba simulando el puerto, y cambiar de base de datos o agregar una segunda fuente no toca las reglas de negocio.

**2. ArchUnit, para que las reglas las verifique el build.** ArchUnit analiza el bytecode compilado dentro de una prueba unitaria. No necesita base de datos ni contexto de Spring, así que cabe en la restricción de este proyecto de tener solo pruebas unitarias. Corre con `./mvnw verify`, y por lo tanto lo aplicarían el quality gate, el `pre-push` y el CI.

Con puertos se agrega la regla que hoy no puede cumplirse: que `..application..` no dependa de `..infrastructure..`.

ArchUnit declara soporte para los archivos de clase de Java 27 desde la versión 1.5.0, según sus notas de versión. No se probó en este proyecto.

## Decisiones de diseño

| Decisión | Por qué | Costo que se acepta |
| :--- | :--- | :--- |
| `SELECT ... FOR UPDATE` sobre la fila de límites de la cuenta y el canal | Validar y consumir ocurre bajo un solo bloqueo, así que las transferencias simultáneas no pueden exceder el límite | Las de una misma cuenta y canal se atienden en fila |
| `INSERT ... ON CONFLICT DO NOTHING` para la fila del día, y upsert en el `PUT` | Dos peticiones que llegan primero a la vez no chocan entre sí | SQL propio de PostgreSQL |
| `lock_timeout` de 5 s en cada conexión | Cubre también el `PUT`, que es SQL nativo; ninguna espera por un bloqueo es indefinida | El cliente debe reintentar ante un `503` |
| Máximo 5 s esperando una conexión del pool y 10 s por sentencia (`statement_timeout`) | Con el pool ocupado o una consulta lenta, el cliente recibe un `503` pronto en vez de esperar 30 s o más | Una migración larga debe ampliar su propio `statement_timeout` |
| `Idempotency-Key` opcional, guardada en la misma transacción que el consumo | El consumo y la clave se confirman juntos o no se confirma ninguno; `UNIQUE` por cuenta y clave resuelve las carreras entre canales | Quien no la envía sigue sin protección ante reintentos |
| Rechazo con `422` y no `200` con `approved: false` | La petición pide consumir límite y no se cumplió; HTTP lo expresa y el motivo viaja en RFC 9457 | El cliente trata un `4xx` como un resultado normal del negocio |
| Commons Text con un `Map` y sin sustitución dentro de los valores | Un dato con forma de plantilla, como `${dailyLimit}` o `${script:...}`, se imprime tal cual | Ninguno relevante aquí |
| OpenAPI como YAML estático | El contrato se escribe antes que el código y es la única fuente | La comparación con el código es una prueba manual (Schemathesis); el build solo comprueba que las referencias del YAML existan |
| Sin pruebas de integración en Maven | Lo pide el enunciado | Lo que depende de PostgreSQL solo se verifica en el smoke test |
| Escaneo de dependencias desactivado | Lo pide el enunciado. Queda en un perfil inactivo: `./mvnw -Psecurity-scan verify` | Una vulnerabilidad nueva en una dependencia no se detecta sola |

## Cómo se trabajó con el agente

El agente es **Claude Code**. El plan completo, con el estado de cada fase, está en [`plan.md`](plan.md).

1. **Plan primero.** Alcance, supuestos y criterios de salida por fase, antes de escribir código.
2. **Esqueleto ejecutable.** Maven, Docker, base de datos y quality gate funcionando, sin lógica de negocio.
3. **Harness antes que dominio.** Reglas, skills, revisor y hooks quedaron probados sobre el esqueleto, así que toda la lógica se escribió ya bajo su control.
4. **Contrato y luego código.** Con `/implement-endpoint`: OpenAPI, dominio, persistencia, servicio, controlador y pruebas de cada capa.
5. **Verificación real.** `/run-smoke` contra PostgreSQL y Jaeger, y una prueba manual del timeout del bloqueo.
6. **Revisión antes del push.** `/pre-push-review` corre el gate y después un subagente revisor, que no recibe conclusiones de quien escribió el código.

**Control de tokens**

- Maven corre siempre con `-B -q`, y el gate guarda la salida completa en un archivo y muestra solo las líneas clave del fallo.
- Los procedimientos viven en skills, que se cargan cuando se usan; `CLAUDE.md` guarda solo lo permanente.
- El gate corre antes que el revisor: no se gastan tokens en código que no compila o no pasa las pruebas.
- El revisor usa un modelo más ligero (Sonnet) y recibe solo la lista de archivos cambiados.

## El harness

| Pieza | Qué hace |
| :--- | :--- |
| `CLAUDE.md` | Invariantes de dinero, concurrencia, errores y capas. Se carga en cada sesión |
| `/implement-endpoint` | Orden de trabajo para un endpoint, empezando por el contrato |
| `/close-coverage-gaps` | Encuentra clases por debajo del 90% y escribe las pruebas que faltan |
| `/run-smoke` | Levanta Docker Compose y corre el smoke test |
| `/pre-push-review` | Gate y revisión; no ejecuta el push |
| `security-quality-reviewer` | Subagente de solo lectura que termina en `DECISION: APPROVE` o `BLOCK` |
| `scripts/quality-gate.sh` | Checks estáticos y `./mvnw verify`. Es el mismo en el skill, el `pre-push` y el CI |
| `.claude/settings.json` | Pide confirmación para `git push`, niega sus variantes forzadas y conecta los hooks |

**Hooks**

| Hook | Momento | Efecto |
| :--- | :--- | :--- |
| `session-start.sh` | Al abrir sesión | Activa los hooks nativos de Git |
| `post-edit-format.sh` | Tras editar un `.java` | Aplica Google Java Style a ese archivo |
| `record-review.sh` | Al terminar el revisor | Guarda el SHA aprobado, o borra el sello si no aprobó |
| `pre-push-guard.sh` | Antes de un comando del agente | Con `exit 2`, bloquea evasiones y pushes sin aprobación |
| `.githooks/pre-push` | En cada `git push`, una vez activado | Exige árbol limpio, solo deja empujar `HEAD` y corre el gate |

Claude Code activa el `pre-push` al abrir sesión. Si trabajas sin el agente, actívalo una vez en tu clon: `git config core.hooksPath .githooks`

La revisión y el push van separados a propósito. Un skill es una instrucción, no una barrera; el bloqueo lo hacen los hooks. Y el sello lo escribe un hook, no el agente que quiere empujar.

### Evidencia

Un push sin revisión y un intento de saltarse el hook, con la salida real de `pre-push-guard.sh`:

```text
$ git push origin main
PUSH BLOQUEADO  El commit 2cc51d0883ca no tiene la aprobacion del revisor security-quality-reviewer.
Siguiente paso: ejecuta /pre-push-review y vuelve a intentar el push.
exit 2

$ git push --no-verify origin main
PUSH BLOQUEADO  Intento de saltarse la barrera de calidad: --no-verify
Siguiente paso: usa un git push normal; el pre-push nativo debe ejecutarse.
exit 2
```

El revisor también encontró problemas reales:

- En la primera revisión, huecos del propio harness: se podía empujar una rama distinta de la revisada o esconder un push en un alias de git. Se cerraron en `7d46aeb`.
- En la revisión de la lógica de negocio, que un monto como `1e2147483647` pasaba la validación. Se reprodujo con una prueba que fallaba y se corrigió en `2cc51d0`.

**Hasta dónde llega.** Los hooks de Claude Code analizan el comando con el mejor esfuerzo posible, y un agente decidido podría falsificar el sello. Lo que no depende de la buena voluntad del agente es el CI, que repite el gate en una máquina limpia.

## Qué se verificó y límites conocidos

| Verificación | Resultado |
| :--- | :--- |
| Quality gate | Pasa, con 97.4% de cobertura de instrucciones solo con pruebas unitarias |
| Smoke test en Docker | 28 de 28 |
| Contrato contra el servicio, con Schemathesis | Sin diferencias. En la primera corrida encontró que un `multipart/form-data` mal formado respondía `500`; ahora responde `415` |
| 10 peticiones simultáneas con la misma `Idempotency-Key` | Una sola consume y las 10 reciben la misma respuesta |
| 20 transferencias simultáneas de 1000.00 contra un límite diario de 5000.00 | 5 aprobadas, 15 rechazadas y consumo final de exactamente 5000.00 |
| Bloqueo retenido desde `psql` | `POST` y `PUT` responden `503` con `Retry-After` a los 5 s. Es una prueba manual: no está en el smoke test |
| Conexión cortada desde `psql` a mitad de un `POST` | Responde `503` con `Retry-After` y no registra consumo. También es manual |
| Conexión cortada desde `psql` durante el `COMMIT` | Responde `500` sin `Retry-After`, porque el resultado es incierto. También es manual |
| Sentencia más lenta que `statement_timeout` | Responde `503` a los 10 s. También es manual |

**Límites conocidos**

- **La idempotencia es opcional.** Si el cliente reintenta sin `Idempotency-Key` un `POST` ya aprobado, vuelve a consumir límite.
- **Las claves no se purgan.** `transfer_approvals` crece una fila por aprobación con clave. Tiene un índice por fecha para una purga futura; al borrar una clave, un reintento vuelve a consumir.
- **Los 5 s cuentan por espera, no por petición.** Una petición formada detrás de otra puede encadenar dos esperas; en una prueba, un `PUT` tardó 7.5 s y terminó bien. No afecta la exactitud del límite. El `statement_timeout` corta cada sentencia a los 10 s.
- **Una cuenta con mucha contención puede ocupar el pool.** Los tiempos máximos acotan la espera de las demás, pero no la evitan. La limitación de peticiones por cuenta corresponde al API gateway.
- **No hay reversas.** Si una transferencia aprobada falla después, el consumo registrado no se devuelve.
- **La imagen Docker no se escanea.** El siguiente paso sería un job manual, para que el resultado del CI no dependa de una base de vulnerabilidades que cambia cada día.
- **Las reglas de capas no las verifica el build**, como se explica en [Arquitectura](#cómo-se-cuidan-estas-reglas-hoy).
