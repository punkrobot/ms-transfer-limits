#!/usr/bin/env bash
# Gate determinista de calidad. Es el mismo para el skill /pre-push-review,
# el hook nativo .githooks/pre-push y GitHub Actions.
#
#   1. Checks estaticos de seguridad e integridad del build (sin red, en milisegundos).
#   2. Una sola corrida de ./mvnw verify: Enforcer, pruebas unitarias, Google Java Style
#      (Spotless) y cobertura JaCoCo >= 90%.
#
# Sale con 0 si todo pasa y con 1 si algo falla. La salida completa de Maven se guarda en
# un log; a la terminal solo llegan las lineas clave, para no inflar el contexto del agente.
set -uo pipefail

cd "$(dirname "$0")/.."

MAIN_SRC="src/main/java"
POM="pom.xml"
errors=0

fail() {
  errors=$((errors + 1))
  printf 'QUALITY GATE  FALLO  %s\n' "$1" >&2
  if [ -n "${2:-}" ]; then
    printf '%s\n' "$2" | sed 's/^/                     /' >&2
  fi
}

# --- 1. Checks estaticos -----------------------------------------------------------------

# Commons Text: prohibidos los interpoladores que resuelven script:, dns:, url: o env:.
hits="$(grep -rnE 'createInterpolator|StringLookupFactory' "$MAIN_SRC" 2>/dev/null || true)"
if [ -n "$hits" ]; then
  fail "Uso prohibido de interpoladores de Commons Text" "$hits"
fi

# Commons Text: quien use StringSubstitutor debe crearlo endurecido, con los dos ajustes que
# exige CLAUDE.md. Los metodos estaticos (StringSubstitutor.replace, replaceSystemProperties)
# construyen uno por dentro sin esos ajustes, por eso tambien se prohiben.
while IFS= read -r file; do
  [ -z "$file" ] && continue
  for setter in 'setDisableSubstitutionInValues(true)' 'setEnableUndefinedVariableException(true)'; do
    if ! grep -qF "$setter" "$file"; then
      fail "StringSubstitutor sin $setter" "$file"
    fi
  done
  hits="$(grep -nE 'StringSubstitutor\.replace(SystemProperties)?\(' "$file" || true)"
  if [ -n "$hits" ]; then
    fail "Metodo estatico de StringSubstitutor, que no aplica el endurecimiento" "$file:$hits"
  fi
done <<EOF
$(grep -rlF 'StringSubstitutor' "$MAIN_SRC" 2>/dev/null || true)
EOF

# Secretos evidentes en archivos versionados o por versionar.
secret_pattern='AKIA[0-9A-Z]{16}|-----BEGIN [A-Z ]*PRIVATE KEY-----|gh[pousr]_[A-Za-z0-9]{36,}|xox[baprs]-[A-Za-z0-9-]{10,}'
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  hits="$(git ls-files -co --exclude-standard -z | xargs -0 grep -nIE "$secret_pattern" 2>/dev/null || true)"
  if [ -n "$hits" ]; then
    fail "Posible secreto en el repositorio" "$(printf '%s\n' "$hits" | cut -c1-120)"
  fi
fi

# Integridad del build: el umbral de cobertura y sus exclusiones no se relajan.
jacoco_block="$(awk '/<artifactId>jacoco-maven-plugin<\/artifactId>/{on=1} on{print} on&&/<\/plugin>/{exit}' "$POM")"
minimums="$(printf '%s\n' "$jacoco_block" | grep -c '<minimum>0.90</minimum>' || true)"
excludes="$(printf '%s\n' "$jacoco_block" | grep -c '<exclude>' || true)"
if [ "$minimums" -ne 2 ]; then
  fail "El umbral de JaCoCo debe ser 0.90 en INSTRUCTION y LINE" "limites en 0.90 encontrados: $minimums"
fi
if [ "$excludes" -ne 1 ] \
  || ! printf '%s\n' "$jacoco_block" | grep -q '<exclude>com/transferlimits/MsTransferLimitsApplication.class</exclude>'; then
  fail "JaCoCo solo puede excluir MsTransferLimitsApplication" "exclusiones encontradas: $excludes"
fi
hits="$(grep -nE '<(jacoco\.skip|spotless\.check\.skip|skipTests|maven\.test\.skip|enforcer\.skip)>' "$POM" || true)"
if [ -n "$hits" ]; then
  fail "El pom.xml no puede desactivar pruebas, formato, cobertura ni Enforcer" "$hits"
fi

if [ "$errors" -gt 0 ]; then
  printf 'QUALITY GATE  %s check(s) estatico(s) fallaron; no se ejecuta Maven.\n' "$errors" >&2
  exit 1
fi

# --- 2. Build y pruebas ------------------------------------------------------------------

log="$(mktemp "${TMPDIR:-/tmp}/quality-gate.XXXXXX")"
if ./mvnw -B -ntp -q verify >"$log" 2>&1; then
  rm -f "$log"
  echo "QUALITY GATE  OK  checks estaticos, Enforcer, pruebas, Google Java Style y cobertura >= 90%"
  exit 0
fi

printf 'QUALITY GATE  FALLO  ./mvnw verify\n' >&2
grep -E '^\[ERROR\]|Tests run:.*(Failures: [1-9]|Errors: [1-9])|FAILURE|violations|Rule violated|covered ratio' "$log" \
  | grep -vE '\[Help 1\]|[Rr]e-run Maven|For more information about the errors|^\[ERROR\] *$' \
  | cut -c1-200 | head -30 >&2
printf 'Log completo: %s\n' "$log" >&2
exit 1
