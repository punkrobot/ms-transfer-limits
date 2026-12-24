---
name: run-smoke
description: Levanta el servicio con Docker Compose y corre las pruebas de humo contra PostgreSQL y Jaeger reales. Úsalo después de cambiar SQL, migraciones, entidades JPA, concurrencia, trazas, configuración, el Dockerfile o docker-compose.yml, porque las pruebas unitarias no ejercitan nada de eso.
---

# Pruebas de humo en Docker

Las pruebas unitarias no tocan la base de datos. Esta es la única verificación de migraciones, mapeo JPA, bloqueos y trazas, y es la misma que corre el CI.

## Pasos

1. **Levanta el stack.** Docker debe estar corriendo.

   ```bash
   docker compose up --build -d --wait
   ```

   Si `--wait` falla, el servicio no llegó a estar sano. Revisa la causa con `docker compose logs --tail 40 ms-transfer-limits`. Los motivos habituales son una migración inválida o un desfase entre entidades y esquema (`ddl-auto=validate`).

2. **Corre el smoke dentro de la red de Compose.**

   ```bash
   docker compose --profile smoke run --rm --build smoke
   ```

   Imprime una línea por verificación (`OK` o `FALLO`) y un resultado final. Sale con código distinto de cero si algo falla.

3. **Si algo falla, diagnostica sin volcar todo el log.**

   ```bash
   docker compose logs --tail 60 ms-transfer-limits | grep -E 'ERROR|WARN|Exception|Caused by'
   ```

   Corrige la causa, vuelve al paso 1 y repite hasta que todo pase.

4. **Limpia al terminar**, pase o falle:

   ```bash
   docker compose --profile smoke down -v
   ```

   Esto borra también el volumen de PostgreSQL, así la siguiente corrida parte de una base vacía.

## Notas

- `scripts/smoke-test.sh` es la fuente de las verificaciones. Para agregar una, edita ese script; no dupliques la lógica aquí.
- Cada verificación que cree datos debe usar un `accountId` propio de la corrida, para que el script pueda ejecutarse varias veces sobre la misma base.
- Si cambiaste una migración ya aplicada, Flyway rechazará el arranque por checksum. En desarrollo, ejecuta el paso 4 y empieza de nuevo.
- Los puertos se cambian con `APP_PORT` y `JAEGER_UI_PORT` si los valores por defecto (8080 y 16686) están ocupados.
