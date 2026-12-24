---
name: close-coverage-gaps
description: Encuentra las clases que están por debajo del 90% de cobertura y escribe las pruebas unitarias que faltan. Úsalo cuando jacoco:check falle, cuando el quality gate reporte cobertura insuficiente o después de agregar lógica nueva.
---

# Cerrar huecos de cobertura

El objetivo es probar comportamiento que hoy no está probado. Subir el número es la consecuencia, no la meta.

## Pasos

1. **Genera el reporte.** Ejecuta `./mvnw -B -q test jacoco:report`.

2. **Lee solo el CSV.** No abras el HTML: es grande y no aporta más. Lista las clases bajo el umbral con:

   ```bash
   awk -F, 'NR>1 { t=$4+$5; if (t>0 && $5/t < 0.90) printf "%5.1f%%  %s.%s  (%d instrucciones sin cubrir)\n", 100*$5/t, $2, $3, $4 }' target/site/jacoco/jacoco.csv | sort -n
   ```

3. **Entiende qué falta.** Abre cada clase listada y su prueba. Identifica las ramas sin cubrir: rechazos, bordes, excepciones, valores nulos o vacíos.

4. **Escribe las pruebas.** Cada prueba nueva debe:
   - ejercitar un comportamiento concreto de la clase;
   - tener al menos una aserción sobre el resultado o el efecto observable;
   - fallar si ese comportamiento se rompe.

5. **Verifica.** Ejecuta `./mvnw -B -q verify`. Si `jacoco:check` sigue fallando, vuelve al paso 2.

## Qué prueba va en cada capa

Las pruebas siguen la misma arquitectura por capas que el código (tabla en `CLAUDE.md`). Cada clase se prueba aislada de las capas vecinas:

| Clase bajo prueba | Cómo se prueba | Qué se simula |
| :--- | :--- | :--- |
| `domain` | JUnit puro, sin Spring | Nada |
| `application.service` | JUnit con Mockito | Los repositorios de `infrastructure.persistence` y el `Clock` |
| `infrastructure.web` | `@WebMvcTest` | El servicio, con `@MockitoBean` |
| `infrastructure.config` | JUnit puro, llamando al método `@Bean` | Nada |
| `infrastructure.persistence` | No tiene prueba unitaria: son interfaces y entidades | Se verifica con `/run-smoke` |

La prueba va en el mismo paquete que la clase que prueba, bajo `src/test/java`.

## Prohibido

- Cambiar el umbral `0.90` o agregar exclusiones a JaCoCo en `pom.xml`. `scripts/quality-gate.sh` lo detecta y falla.
- Escribir pruebas sin aserciones, o que solo llamen métodos para que cuenten como ejecutados.
- Borrar o simplificar código de producción para que el porcentaje suba.
- Romper las capas para que algo sea más fácil de probar: mover lógica de un servicio a un controlador, hacer que un controlador use un repositorio, o agregar un `import` que la tabla de `CLAUDE.md` no permite.
- Agregar pruebas que levanten base de datos o contenedores: el build de Maven solo corre pruebas unitarias.

## Si una clase no se puede cubrir

Si algo solo es alcanzable con una base de datos real (por ejemplo una consulta nativa), no fuerces una prueba artificial. Mueve la lógica que sí es probable a una clase aparte y deja la parte de persistencia para `/run-smoke`. Si aun así no alcanza, detente y explica el caso en lugar de tocar el umbral.
