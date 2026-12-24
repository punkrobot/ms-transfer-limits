---
name: implement-endpoint
description: Crea o modifica un endpoint REST del microservicio empezando por el contrato OpenAPI. Úsalo cuando haya que agregar una ruta, cambiar un request o response, o agregar un código de error a la API.
---

# Implementar un endpoint, contrato primero

Las reglas del proyecto (validación de `accountId`, montos, RFC 9457, Commons Text, concurrencia) están en `CLAUDE.md`. Léelas ahí; este skill solo describe el orden de trabajo, para que sirva igual en otro microservicio.

## Pasos

1. **Contrato.** Edita `src/main/resources/static/openapi/openapi.yaml` antes que cualquier clase Java. Define ruta, parámetros, request, response de éxito y cada response de error con `application/problem+json`. Los controladores no llevan anotaciones OpenAPI: el YAML es la única fuente del contrato.

2. **DTOs.** Crea `record` en `application/dto` con Bean Validation. Los nombres y tipos de los campos deben coincidir con el contrato.

3. **Servicio.** Pon la lógica en `application/service`. El controlador no contiene reglas de negocio ni accede a repositorios.

4. **Controlador.** Agrega el método en `infrastructure/web`. Valida las variables de ruta igual que el cuerpo.

5. **Errores.** Mapea cada excepción nueva en `GlobalExceptionHandler` a un `ProblemDetail` con `type`, `title`, `status`, `detail`, `instance` y `traceId`. Ningún error puede salir en otro formato.

6. **Pruebas unitarias.** Como mínimo:
   - Servicio: caso feliz, cada rechazo y los bordes exactos de cada límite.
   - Controlador con `@WebMvcTest` y el servicio simulado: un caso por cada código de respuesta del contrato, comprobando el `Content-Type` y los campos del problem detail.

7. **Verifica.** Ejecuta `./mvnw -B -q spotless:apply test`. Si la cobertura baja del 90%, usa `/close-coverage-gaps`.

8. **Compara con el contrato.** Relee el YAML del paso 1 y confirma que cada código, campo y tipo implementado coincide. Si al implementar cambió algo, actualiza el YAML en el mismo commit.

## Si tocaste SQL, JPA, concurrencia o configuración

Las pruebas unitarias no ejercitan la base de datos. Ejecuta `/run-smoke` antes de dar el trabajo por terminado.
