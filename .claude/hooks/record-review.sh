#!/usr/bin/env bash
# SubagentStop (matcher: security-quality-reviewer): sella la aprobacion del revisor.
#
# El sello lo escribe este hook y no el agente: quien quiere empujar no es quien se aprueba.
# Si la ultima linea del revisor es "DECISION: APPROVE" y el arbol esta limpio, guarda el SHA
# de HEAD en .git/claude-review-approved. En cualquier otro caso borra el sello.
#
# Nunca bloquea al subagente (siempre sale con 0). Deja una linea por ejecucion en
# .git/claude-review.log con el modelo que corrio la revision y los nombres de los campos
# recibidos, para poder auditar el formato real del payload.
set -uo pipefail

payload="$(cat)"

cd "${CLAUDE_PROJECT_DIR:-$(cd "$(dirname "$0")/../.." && pwd)}" || exit 0
git rev-parse --is-inside-work-tree >/dev/null 2>&1 || exit 0

stamp="$(git rev-parse --git-path claude-review-approved)"
log="$(git rev-parse --git-path claude-review.log)"

# Imprime tres lineas: campos del payload, tipo de agente y decision (APPROVE, BLOCK o NONE).
parsed="$(printf '%s' "$payload" | python3 -I -c '
import json, sys

try:
    data = json.load(sys.stdin)
except Exception:
    print("payload-invalido"); print(""); print("NONE"); sys.exit(0)

agent = data.get("agent_type") or data.get("subagent_type") or ""
message = data.get("last_assistant_message") or ""

if not message:
    # Respaldo: ultimo texto del asistente en la transcripcion del subagente.
    path = data.get("agent_transcript_path") or ""
    try:
        with open(path, encoding="utf-8") as fh:
            for line in fh:
                try:
                    entry = json.loads(line)
                except Exception:
                    continue
                if entry.get("type") != "assistant":
                    continue
                content = (entry.get("message") or {}).get("content")
                if isinstance(content, str):
                    message = content
                elif isinstance(content, list):
                    text = "\n".join(b.get("text", "") for b in content
                                     if isinstance(b, dict) and b.get("type") == "text")
                    if text.strip():
                        message = text
    except Exception:
        pass

lines = [l.strip().strip("*`_ ").strip() for l in str(message).splitlines() if l.strip()]
last = lines[-1] if lines else ""
decision = {"DECISION: APPROVE": "APPROVE", "DECISION: BLOCK": "BLOCK"}.get(last, "NONE")

model = data.get("model")
if isinstance(model, dict):
    model = model.get("id") or model.get("name") or ""
# El valor va a una bitacora: solo caracteres de un identificador de modelo.
model = "".join(c for c in str(model or "") if c.isalnum() or c in "-._[]")[:64]

print(",".join(sorted(data.keys())))
print(agent)
print(decision)
print(model)
' 2>/dev/null)"

fields="$(printf '%s\n' "$parsed" | sed -n '1p')"
agent="$(printf '%s\n' "$parsed" | sed -n '2p')"
decision="$(printf '%s\n' "$parsed" | sed -n '3p')"
decision="${decision:-NONE}"
model="$(printf '%s\n' "$parsed" | sed -n '4p')"
model="${model:-desconocido}"

head_sha="$(git rev-parse HEAD 2>/dev/null || true)"

# El matcher ya filtra por tipo de agente; esto es una segunda comprobacion que no depende
# de el. Otro subagente no toca el sello. Un payload sin tipo de agente no permite saber
# quien aprobo, asi que se trata como no aprobado.
if [ -n "$agent" ] && [ "$agent" != "security-quality-reviewer" ]; then
  exit 0
fi
if [ -z "$agent" ]; then
  rm -f "$stamp"
  printf '%s decision=%s head=%s accion="sello borrado: payload sin agent_type" campos=%s\n' \
    "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$decision" "${head_sha:0:12}" "${fields:-sin-datos}" >>"$log"
  exit 0
fi

action="sello borrado"

if [ "$decision" = "APPROVE" ] && [ -n "$head_sha" ]; then
  if [ -z "$(git status --porcelain 2>/dev/null)" ]; then
    printf '%s\n' "$head_sha" >"$stamp"
    action="sello escrito"
  else
    rm -f "$stamp"
    action="sello borrado: arbol con cambios sin commit"
  fi
else
  rm -f "$stamp"
fi

printf '%s decision=%s head=%s modelo=%s accion="%s" campos=%s\n' \
  "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$decision" "${head_sha:0:12}" "$model" "$action" \
  "${fields:-sin-datos}" >>"$log"
exit 0
