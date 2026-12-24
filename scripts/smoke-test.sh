#!/usr/bin/env bash
# Pruebas de humo contra el servicio levantado con Docker Compose.
#
#   Dentro de la red:  docker compose --profile smoke run --rm smoke
#   Desde el host:     ./scripts/smoke-test.sh        (requiere bash, curl y jq)
#
# Variables: BASE_URL (servicio) y JAEGER_URL (API de consulta de Jaeger).
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8080}"
JAEGER_URL="${JAEGER_URL:-http://localhost:16686}"
SERVICE_NAME="ms-transfer-limits"

passed=0
failed=0

ok() {
  passed=$((passed + 1))
  printf '  OK     %s\n' "$1"
}

ko() {
  failed=$((failed + 1))
  printf '  FALLO  %s\n' "$1"
  if [ -n "${2:-}" ]; then
    printf '         %s\n' "$2"
  fi
}

# Uso: http_status <url>  -> imprime el codigo HTTP ("000" si no hubo conexion)
http_status() {
  curl -s -o /dev/null -w '%{http_code}' --max-time 10 "$1" || true
}

check_status() {
  local name="$1" url="$2" expected="$3" actual
  actual="$(http_status "$url")"
  if [ "$actual" = "$expected" ]; then
    ok "$name ($actual)"
  else
    ko "$name" "esperado $expected, recibido $actual en $url"
  fi
}

echo "Smoke test contra $BASE_URL"

# 1. Salud del servicio, incluida la base de datos.
health="$(curl -s --max-time 10 "$BASE_URL/actuator/health" || true)"
if [ "$(printf '%s' "$health" | jq -r '.status' 2>/dev/null)" = "UP" ]; then
  ok "GET /actuator/health reporta UP"
else
  ko "GET /actuator/health reporta UP" "respuesta: $health"
fi
if [ "$(printf '%s' "$health" | jq -r '.components.db.status' 2>/dev/null)" = "UP" ]; then
  ok "La base de datos reporta UP"
else
  ko "La base de datos reporta UP" "respuesta: $health"
fi

# 2. Contrato OpenAPI estatico y Swagger UI apuntando a el.
check_status "GET /openapi/openapi.yaml" "$BASE_URL/openapi/openapi.yaml" 200
check_status "GET /swagger-ui/index.html" "$BASE_URL/swagger-ui/index.html" 200
swagger_url="$(curl -s --max-time 10 "$BASE_URL/v3/api-docs/swagger-config" | jq -r '.url' 2>/dev/null || true)"
if [ "$swagger_url" = "/openapi/openapi.yaml" ]; then
  ok "Swagger UI muestra el YAML estatico"
else
  ko "Swagger UI muestra el YAML estatico" "url configurada: $swagger_url"
fi

# 3. Trazas OpenTelemetry: las peticiones anteriores deben haber llegado a Jaeger.
#    Se usa la API v3 de Jaeger 2.x (la antigua /api/traces ya no existe). El exportador
#    envia por lotes, por eso se reintenta unos segundos.
traces=0
for _ in $(seq 1 20); do
  from="$(jq -rn '(now - 3600) | todate')"
  to="$(jq -rn '(now + 60) | todate')"
  traces="$(curl -s --max-time 10 -G "$JAEGER_URL/api/v3/traces" \
    --data-urlencode "query.service_name=$SERVICE_NAME" \
    --data-urlencode "query.start_time_min=$from" \
    --data-urlencode "query.start_time_max=$to" \
    | jq -s '[.[].result.resourceSpans[]?.scopeSpans[]?.spans[]?] | length' 2>/dev/null || echo 0)"
  if [ "${traces:-0}" -gt 0 ] 2>/dev/null; then
    break
  fi
  sleep 2
done
if [ "${traces:-0}" -gt 0 ] 2>/dev/null; then
  ok "Jaeger recibio $traces spans de $SERVICE_NAME"
else
  ko "Jaeger recibio spans de $SERVICE_NAME" "sin trazas en $JAEGER_URL tras 40 s"
fi

echo
echo "Resultado: $passed correctas, $failed fallidas"
[ "$failed" -eq 0 ]
