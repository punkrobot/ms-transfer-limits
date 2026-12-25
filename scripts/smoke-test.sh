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

# Solo cuentan las trazas de esta corrida, no las de una anterior sobre la misma pila.
STARTED_AT="$(date -u +%Y-%m-%dT%H:%M:%SZ)"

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

# 3. API de negocio. La cuenta es unica por corrida para poder repetir el script sobre la misma base.
ACCOUNT="acc-smoke-$(date +%s)-$$"
API="$BASE_URL/api/v1/accounts/$ACCOUNT"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

# Uso: request <metodo> <url> [cuerpo]  -> deja el resultado en $code, $ctype y $body
request() {
  local args=(-s -o "$work/body" -w '%{http_code} %{content_type}' --max-time 30 -X "$1")
  if [ $# -ge 3 ]; then
    args+=(-H 'Content-Type: application/json' -d "$3")
  fi
  : >"$work/body"
  read -r code ctype <<<"$(curl "${args[@]}" "$2" || true)"
  body="$(cat "$work/body")"
}

# Uso: check_json <nombre> <codigo esperado> <filtro jq que debe ser true>
check_json() {
  if [ "$code" = "$2" ] && printf '%s' "$body" | jq -e "$3" >/dev/null 2>&1; then
    ok "$1 ($code)"
  else
    ko "$1" "esperado $2 con $3; recibido $code: $body"
  fi
}

# Igual que check_json, pero exige ademas el formato RFC 9457 completo.
check_problem() {
  case "$ctype" in
    application/problem+json*) ;;
    *)
      ko "$1" "Content-Type: $ctype"
      return
      ;;
  esac
  check_json "$1" "$2" "(.type and .title and .detail and .instance) and .status == $2
    and (.traceId | test(\"^[0-9a-f]{32}$\") and . != (\"0\" * 32)) and ($3)"
}

transfer() {
  request POST "$API/transfer-validations" "{\"channelId\": \"$1\", \"amount\": $2}"
}

request GET "$API/limits"
check_problem "GET limits sin configurar" 404 '.errorCode == "LIMITS_NOT_CONFIGURED"'
transfer WEB 1.00
check_problem "POST sin limites configurados" 404 '.errorCode == "LIMITS_NOT_CONFIGURED"'
request PUT "$API/limits/WEB" '{"dailyLimit": 1500.00, "perOperationLimit": 1000.00}'
check_json "PUT crea los limites" 200 '.dailyLimit == 1500 and .dailyConsumed == 0'
transfer WEB 1000.00
check_json "POST igual al limite por operacion se aprueba" 200 \
  '.status == "APPROVED" and .dailyConsumedAfter == 1000 and .remainingDailyLimit == 500'
transfer WEB 1000.01
check_problem "POST sobre el limite por operacion" 422 \
  '.rejectionReason == "PER_OPERATION_LIMIT_EXCEEDED" and (.detail | contains("1000.01 MXN"))'
transfer WEB 500.01
check_problem "POST sobre el limite diario" 422 \
  '.rejectionReason == "DAILY_LIMIT_EXCEEDED" and .limitContext.dailyConsumed == 1000'
transfer WEB 500.00
check_json "POST igual al limite diario se aprueba" 200 '.remainingDailyLimit == 0'
request PUT "$API/limits/WEB" '{"dailyLimit": 100.00, "perOperationLimit": 100.00}'
check_json "PUT por debajo de lo consumido conserva el consumo" 200 \
  '.dailyConsumed == 1500 and .remainingDailyLimit == 0'
request GET "$API/limits"
check_json "GET muestra limites y consumo; los rechazos no consumen" 200 \
  '(.limits | length) == 1 and .limits[0].dailyConsumed == 1500'
if curl -s -o /dev/null -D - --max-time 10 "$API/limits" | grep -qi '^cache-control: no-store'; then
  ok "Las respuestas de la API no se guardan en cache"
else
  ko "Las respuestas de la API no se guardan en cache" "falta Cache-Control: no-store"
fi
transfer WEB 0
check_problem "POST con monto cero" 400 '.errors[0].field == "amount"'
request PUT "$API/limits/WEB" '{"dailyLimit": 1.00, "perOperationLimit": 2.00}'
check_problem "PUT con limites incoherentes" 400 '.errorCode == "INVALID_LIMITS"'
request GET "$BASE_URL/api/v1/accounts/acc.invalida/limits"
check_problem "GET con accountId invalido" 400 '.errors[0].field == "accountId"'
request PUT "$API/limits/ATM" '{"dailyLimit": 2.00, "perOperationLimit": 1.00}'
check_problem "PUT con canal invalido" 400 '.errors[0].field == "channelId"'
code="$(curl -s -o "$work/body" -w '%{http_code}' --max-time 10 -X POST \
  -H 'Content-Type: multipart/form-data' -d 'x' "$API/transfer-validations" || true)"
body="$(cat "$work/body")"
check_json "POST multipart mal formado" 415 '.errorCode == "UNSUPPORTED_MEDIA_TYPE"'
request DELETE "$API/limits"
check_problem "DELETE no soportado" 405 '.errorCode == "METHOD_NOT_ALLOWED"'
request GET "$BASE_URL//"
check_problem "Ruta que no es un URI valido" 404 '.errorCode == "NOT_FOUND"'

# 4. Concurrencia: 20 transferencias de 1000.00 a la vez contra un limite diario de 5000.00, en un
#    canal nuevo para incluir la carrera por crear la primera fila del dia.
request PUT "$API/limits/MOBILE_APP" '{"dailyLimit": 5000.00, "perOperationLimit": 1000.00}'
for i in $(seq 1 20); do
  curl -s -o /dev/null -w '%{http_code}\n' --max-time 30 -X POST \
    -H 'Content-Type: application/json' -d '{"channelId": "MOBILE_APP", "amount": 1000.00}' \
    "$API/transfer-validations" >"$work/race-$i" &
done
wait
codes="$(cat "$work"/race-* | sort | uniq -c | awk '{printf "%s%sx%s", sep, $1, $2; sep=" "}')"
if [ "$codes" = "5x200 15x422" ]; then
  ok "20 transferencias simultaneas: 5 aprobadas y 15 rechazadas"
else
  case "$codes" in
    *x503*) hint=" (503 es un timeout de bloqueo, no una violacion del limite)" ;;
    *) hint="" ;;
  esac
  ko "20 transferencias simultaneas: 5 aprobadas y 15 rechazadas" "recibido: $codes$hint"
fi
request GET "$API/limits"
check_json "El consumo tras la rafaga es exactamente 5000.00" 200 \
  '.limits[] | select(.channelId == "MOBILE_APP") | .dailyConsumed == 5000'

# 5. Idempotencia: 10 peticiones a la vez con la misma clave consumen una sola vez, y todas reciben
#    exactamente la misma respuesta.
keyed() {
  curl -s -o "$3" -w '%{http_code}\n' --max-time 30 -X POST -H 'Content-Type: application/json' \
    -H "Idempotency-Key: $1" -d "{\"channelId\": \"BRANCH\", \"amount\": $2}" "$API/transfer-validations"
}
request PUT "$API/limits/BRANCH" '{"dailyLimit": 5000.00, "perOperationLimit": 1000.00}'
for i in $(seq 1 10); do
  keyed clave-1 100.00 "$work/same-body-$i" >"$work/same-code-$i" &
done
wait
codes="$(cat "$work"/same-code-* | sort | uniq -c | awk '{printf "%s%sx%s", sep, $1, $2; sep=" "}')"
bodies="$(for f in "$work"/same-body-*; do cat "$f"; echo; done | sort -u | wc -l | tr -d ' ')"
if [ "$codes" = "10x200" ] && [ "$bodies" = "1" ]; then
  ok "10 peticiones simultaneas con la misma clave reciben la misma aprobacion"
else
  ko "10 peticiones simultaneas con la misma clave reciben la misma aprobacion" \
    "codigos: $codes; respuestas distintas: $bodies"
fi
request GET "$API/limits"
check_json "La clave repetida consumio una sola vez" 200 \
  '.limits[] | select(.channelId == "BRANCH") | .dailyConsumed == 100'
code="$(keyed clave-1 100.01 "$work/body" || true)"
if [ "$code" = "409" ] && jq -e '.errorCode == "IDEMPOTENCY_KEY_REUSED"' "$work/body" >/dev/null 2>&1; then
  ok "La misma clave con otro monto se rechaza (409)"
else
  ko "La misma clave con otro monto se rechaza (409)" "recibido $code: $(cat "$work/body")"
fi

# 6. Trazas OpenTelemetry: las validaciones anteriores deben haber llegado a Jaeger.
#    Se usa la API v3 de Jaeger 2.x (la antigua /api/traces ya no existe). El exportador
#    envia por lotes, por eso se reintenta unos segundos.
traces=0
for _ in $(seq 1 20); do
  to="$(jq -rn '(now + 60) | todate')"
  traces="$(curl -s --max-time 10 -G "$JAEGER_URL/api/v3/traces" \
    --data-urlencode "query.service_name=$SERVICE_NAME" \
    --data-urlencode "query.start_time_min=$STARTED_AT" \
    --data-urlencode "query.start_time_max=$to" \
    | jq -s '[.[].result.resourceSpans[]?.scopeSpans[]?.spans[]? | select(.name == "transfer.validation")]
        | length' 2>/dev/null || echo 0)"
  if [ "${traces:-0}" -gt 0 ] 2>/dev/null; then
    break
  fi
  sleep 2
done
if [ "${traces:-0}" -gt 0 ] 2>/dev/null; then
  ok "Jaeger recibio $traces spans transfer.validation"
else
  ko "Jaeger recibio spans transfer.validation" "sin trazas en $JAEGER_URL tras 40 s"
fi

echo
echo "Resultado: $passed correctas, $failed fallidas"
[ "$failed" -eq 0 ]
