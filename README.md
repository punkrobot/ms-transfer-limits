# MS-TRANSFER-LIMITS

Microservicio que decide si una transferencia puede hacerse según los límites de una cuenta: un límite por operación y un límite diario por canal (app móvil, web y sucursal). Registra el consumo del día y rechaza lo que lo exceda.

> **Estado:** los endpoints de límites y de validación de transferencias ya funcionan y están descritos en el contrato OpenAPI. Falta agregar a este documento la estrategia de trabajo con el agente, las decisiones de diseño y los ejemplos de uso.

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

## Supuesto de seguridad

El servicio no autentica ni autoriza: quien lo alcance puede consultar y cambiar los límites de cualquier cuenta. Se asume que eso lo resuelve un componente anterior, como un API gateway. Docker Compose solo publica el puerto en `127.0.0.1`. No lo expongas sin esa protección.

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

Un esbozo con las reglas de la tabla (no está compilado en este repositorio):

```java
class ArchitectureTest {

  private static final JavaClasses CLASSES =
      new ClassFileImporter()
          .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
          .importPackages("com.transferlimits");

  @Test
  void elDominioNoDependeDeFrameworksNiDeOtrasCapas() {
    noClasses()
        .that().resideInAPackage("..domain..")
        .should().dependOnClassesThat()
        .resideInAnyPackage(
            "org.springframework..", "jakarta.persistence..",
            "..application..", "..infrastructure..")
        .check(CLASSES);
  }

  @Test
  void losControladoresNoUsanPersistencia() {
    noClasses()
        .that().resideInAPackage("..infrastructure.web..")
        .should().dependOnClassesThat()
        .resideInAPackage("..infrastructure.persistence..")
        .check(CLASSES);
  }

  @Test
  void laPersistenciaNoConoceLasCapasSuperiores() {
    noClasses()
        .that().resideInAPackage("..infrastructure.persistence..")
        .should().dependOnClassesThat()
        .resideInAnyPackage("..application..", "..infrastructure.web..")
        .check(CLASSES);
  }
}
```

Con puertos se agrega la regla que hoy no puede cumplirse: que `..application..` no dependa de `..infrastructure..`.

ArchUnit declara soporte para los archivos de clase de Java 27 desde la versión 1.5.0, según sus notas de versión. No se probó en este proyecto.
