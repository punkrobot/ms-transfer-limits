#!/usr/bin/env bash
# PostToolUse (Edit|Write): aplica Google Java Style al archivo .java recien editado.
#
# Formatea solo ese archivo (-DspotlessFiles) para no tocar el resto del arbol. Ignora
# cualquier archivo que no sea Java del proyecto. Si el formateador falla, casi siempre por
# un error de sintaxis, sale con 2 para que el agente vea el motivo y lo corrija.
set -uo pipefail

payload="$(cat)"

if command -v jq >/dev/null 2>&1; then
  file="$(printf '%s' "$payload" | jq -r '.tool_input.file_path // empty' 2>/dev/null)"
else
  file="$(printf '%s' "$payload" | python3 -I -c \
    'import json,sys; print(json.load(sys.stdin).get("tool_input",{}).get("file_path",""))' 2>/dev/null)"
fi

case "${file:-}" in
  *.java) ;;
  *) exit 0 ;;
esac

root="${CLAUDE_PROJECT_DIR:-$(cd "$(dirname "$0")/../.." && pwd)}"
cd "$root" || exit 0

case "$file" in
  "$root"/src/*) rel="${file#"$root"/}" ;;
  src/*) rel="$file" ;;
  *) exit 0 ;;
esac
[ -f "$rel" ] || exit 0

# spotlessFiles recibe una expresion regular sobre la ruta absoluta del archivo.
pattern=".*/$(printf '%s' "$rel" | sed 's/\./\\./g')"

if ! output="$(./mvnw -B -ntp -q spotless:apply -DspotlessFiles="$pattern" 2>&1)"; then
  printf 'No se pudo aplicar Google Java Style a %s. Revisa errores de sintaxis.\n' "$rel" >&2
  printf '%s\n' "$output" | grep -E '^\[ERROR\]' | grep -vE '\[Help 1\]|[Rr]e-run Maven|For more information|^\[ERROR\] *$' \
    | cut -c1-200 | head -6 >&2
  exit 2
fi
exit 0
