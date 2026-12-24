---
name: implement-endpoint
description: Crea o modifica un endpoint REST del microservicio empezando por el contrato OpenAPI y respetando la arquitectura por capas del repositorio. Úsalo cuando haya que agregar una ruta, cambiar un request o response, agregar un código de error a la API, o escribir cualquier clase nueva de controlador, servicio, DTO, entidad o repositorio.
---

# Implementar un endpoint, contrato primero

Las invariantes de negocio (dinero, concurrencia, Commons Text, RFC 9457) están en `CLAUDE.md`; léelas antes de empezar. Este skill fija el orden de trabajo y dónde va cada clase.

## Reglas de arquitectura

Capas simples: `web → application → persistence`, y todas pueden usar `domain`. Antes de crear una clase, decide su paquete con esta tabla. Antes de agregar un `import`, comprueba que la tabla lo permite.

| Paquete | Qué va aquí | Puede importar | No puede importar |
| :--- | :--- | :--- | :--- |
| `domain` | Enums, tipos de valor, excepciones de negocio | Solo el JDK | Spring, JPA y cualquier otro paquete del proyecto |
| `application.dto` | Records de request y response | `domain`, Bean Validation | `infrastructure` |
| `application.service` | Casos de uso y transacciones | `domain`, `application.dto`, `infrastructure.persistence` | `infrastructure.web` |
| `infrastructure.persistence` | Entidades JPA y repositorios | `domain` | `application`, `infrastructure.web` |
| `infrastructure.web` | Controladores y manejo de errores | `application`, `domain` | `infrastructure.persistence` |

- Un controlador nunca llama a un repositorio ni recibe o devuelve una entidad JPA.
- `@Transactional` va solo en servicios.
- El servicio convierte las entidades a records de `application.dto`; ninguna entidad sale de él.
- Las excepciones de negocio se definen en `domain` y se traducen a HTTP solo en `infrastructure.web`.
- Si una clase no encaja en ningún paquete, detente y pregúntalo. No crees paquetes nuevos por tu cuenta.

## Pasos

1. **Contrato.** Edita `src/main/resources/static/openapi/openapi.yaml` antes que cualquier clase Java. Define ruta, parámetros, request, response de éxito y cada response de error con `application/problem+json`. Los controladores no llevan anotaciones OpenAPI: el YAML es la única fuente del contrato.

2. **Dominio** (`domain`). Agrega los enums, tipos de valor y excepciones de negocio que el caso necesite. Sin anotaciones de Spring ni de JPA.

3. **DTOs** (`application.dto`). Crea `record` con Bean Validation. Los nombres y tipos de los campos deben coincidir con el contrato.

4. **Persistencia** (`infrastructure.persistence`). Solo si el caso lo requiere: entidad y método de repositorio. SQL nativo siempre con parámetros enlazados.

5. **Servicio** (`application.service`). Aquí vive la regla de negocio y la transacción. Usa los repositorios directamente y devuelve records, nunca entidades.

6. **Controlador** (`infrastructure.web`). Recibe, valida la forma (cuerpo y variables de ruta), delega en el servicio y devuelve su resultado. Sin condicionales de negocio.

7. **Errores** (`infrastructure.web`). Mapea cada excepción nueva en `GlobalExceptionHandler` a un `ProblemDetail` con `type`, `title`, `status`, `detail`, `instance` y `traceId`. Ningún error puede salir en otro formato.

8. **Pruebas unitarias**, una clase de prueba por capa:
   - Dominio: pruebas simples, sin Spring.
   - Servicio: con los repositorios simulados con Mockito. Caso feliz, cada rechazo y los bordes exactos de cada límite.
   - Controlador: `@WebMvcTest` con el servicio simulado (`@MockitoBean`). Un caso por cada código de respuesta del contrato, comprobando el `Content-Type` y los campos del problem detail.

9. **Verifica.** Ejecuta `./mvnw -B -q spotless:apply test`. Si la cobertura baja del 90%, usa `/close-coverage-gaps`.

10. **Repasa antes de terminar.**
    - Arquitectura: abre los `import` de cada clase que creaste o tocaste y contrástalos con la tabla.
    - Contrato: relee el YAML del paso 1 y confirma que cada código, campo y tipo implementado coincide. Si al implementar cambió algo, actualiza el YAML en el mismo commit.

## Si tocaste SQL, JPA, concurrencia o configuración

Las pruebas unitarias no ejercitan la base de datos. Ejecuta `/run-smoke` antes de dar el trabajo por terminado.
