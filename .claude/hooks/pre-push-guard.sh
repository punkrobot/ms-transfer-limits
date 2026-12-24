#!/usr/bin/env bash
# PreToolUse (Bash): guardia del push. Ligero y sin Maven.
#
# No corre el quality gate: eso lo hace .githooks/pre-push, la barrera nativa de Git. Este
# hook impide que el agente se salte esa barrera y exige la aprobacion del revisor:
#
#   1. Sale de inmediato si el comando no es un git push.
#   2. Bloquea --no-verify, pushes forzados, cambios de core.hooksPath y alias de git que
#      puedan esconder un push.
#   3. Exige core.hooksPath=.githooks, arbol limpio y sello del revisor para HEAD.
#
# Que refs se empujan no se ve desde aqui: eso lo valida el pre-push nativo, que recibe la
# lista real de Git.
#
# Bloquea con exit 2 y explica en stderr el siguiente paso. El analisis del comando es de
# mejor esfuerzo; por eso la garantia final es el pre-push nativo y no este hook.
set -uo pipefail

payload="$(cat)"

# Salida rapida: casi ningun comando menciona un push ni la configuracion de hooks.
case "$payload" in
  *push* | *hooksPath* | *hookspath*) ;;
  *) exit 0 ;;
esac

block() {
  printf 'PUSH BLOQUEADO  %s\n' "$1" >&2
  if [ -n "${2:-}" ]; then
    printf 'Siguiente paso: %s\n' "$2" >&2
  fi
  exit 2
}

# Imprime "PUSH" si hay un git push y "BYPASS:<motivo>" por cada intento de evasion.
analysis="$(printf '%s' "$payload" | python3 -I -c '
import json, re, sys

try:
    command = json.load(sys.stdin).get("tool_input", {}).get("command", "") or ""
except Exception:
    print("UNPARSED"); sys.exit(0)

import shlex

PUNCT = ";&|()"
WRAPPERS = {"command", "builtin", "env", "time", "nice", "nohup", "sudo", "exec", "noglob",
            "stdbuf", "timeout"}
SHELLS = {"sh", "bash", "zsh", "dash", "ksh"}
GIT_OPTS_WITH_ARG = {"-C", "-c", "--git-dir", "--work-tree", "--namespace", "--exec-path",
                     "--config-env"}
ASSIGNMENT = re.compile(r"^[A-Za-z_]\w*=")
found = []


def simple_commands(text):
    # Quita los cuerpos de heredoc (mensajes de commit) y separa por operadores de shell.
    text = re.sub(r"<<-?\s*([\x27\x22]?)(\w+)\1([^\n]*)\n.*?\n[ \t]*\2[ \t]*(?=\n|$)", r"\3",
                  text, flags=re.S)
    text = text.replace("\n", " ; ")
    lexer = shlex.shlex(text, posix=True, punctuation_chars=PUNCT)
    lexer.whitespace_split = True
    lexer.commenters = ""
    try:
        tokens = list(lexer)
    except ValueError:
        tokens = text.split()
    current = []
    for token in tokens:
        if token and all(ch in PUNCT for ch in token):
            if current:
                yield current
            current = []
        else:
            current.append(token)
    if current:
        yield current


def analyze(tokens, depth=0):
    i = 0
    while i < len(tokens):
        token = tokens[i]
        if ASSIGNMENT.match(token):
            if "hookspath" in token.lower():
                found.append("BYPASS:variable de entorno que cambia core.hooksPath")
            i += 1
            continue
        if token.rsplit("/", 1)[-1] in WRAPPERS:
            i += 1
            while i < len(tokens) and (tokens[i].startswith("-") or ASSIGNMENT.match(tokens[i])
                                       or re.match(r"^\d+[smhd]?$", tokens[i])):
                i += 1
            continue
        break
    if i >= len(tokens):
        return
    program = tokens[i].rsplit("/", 1)[-1]
    rest = tokens[i + 1:]

    if program in SHELLS and depth < 3:
        for j, token in enumerate(rest):
            if re.match(r"^-[A-Za-z]*c[A-Za-z]*$", token) and j + 1 < len(rest):
                for nested in simple_commands(rest[j + 1]):
                    analyze(nested, depth + 1)
                return
        return
    if program == "eval" and depth < 3:
        for nested in simple_commands(" ".join(rest)):
            analyze(nested, depth + 1)
        return
    if program != "git":
        return

    j = 0
    global_opts = []
    while j < len(rest):
        token = rest[j]
        if token in GIT_OPTS_WITH_ARG:
            global_opts.extend(rest[j:j + 2])
            j += 2
        elif token.startswith("-"):
            global_opts.append(token)
            j += 1
        else:
            break
    # Un alias definido en linea puede esconder un push: git -c alias.x="push --no-verify" x
    if any(re.match(r"(?i)^alias\.", opt) for opt in global_opts):
        found.append("BYPASS:alias de git definido en linea")
    if j >= len(rest):
        return
    subcommand, args = rest[j], rest[j + 1:]

    if subcommand == "config":
        joined = " ".join(args).lower()
        if "hookspath" in joined and not (args and args[-1] == ".githooks"):
            found.append("BYPASS:cambio de core.hooksPath")
        if any(re.match(r"^alias\.", arg.lower()) for arg in args):
            found.append("BYPASS:definicion de un alias de git")
        return
    if subcommand != "push":
        return

    found.append("PUSH")
    if any("hookspath" in opt.lower() for opt in global_opts):
        found.append("BYPASS:-c core.hooksPath")
    for arg in args:
        # Git acepta abreviaturas no ambiguas de las opciones largas.
        if len(arg) >= len("--no-veri") and "--no-verify".startswith(arg):
            found.append("BYPASS:--no-verify")
        elif arg.startswith("--for") and ("--force".startswith(arg) or arg.startswith("--force")):
            found.append("BYPASS:" + arg.split("=")[0])
        elif re.match(r"^-[A-Za-z]*f[A-Za-z]*$", arg):
            found.append("BYPASS:-f")
        elif arg.startswith("+") and len(arg) > 1:
            found.append("BYPASS:refspec con + (push forzado)")


for simple in simple_commands(command):
    analyze(simple)
print("\n".join(dict.fromkeys(found)))
' 2>/dev/null)" || analysis="UNPARSED"

# Sin python3 o con un payload ilegible: se asume que es un push si asi lo parece.
if [ "$analysis" = "UNPARSED" ] || { [ -z "$analysis" ] && ! command -v python3 >/dev/null 2>&1; }; then
  if printf '%s' "$payload" | grep -qE 'git[^;&|]*[[:space:]]push([[:space:]"]|$)'; then
    analysis="PUSH"
  else
    exit 0
  fi
fi

bypass="$(printf '%s\n' "$analysis" | sed -n 's/^BYPASS://p' | head -1)"
if [ -n "$bypass" ]; then
  block "Intento de saltarse la barrera de calidad: $bypass" \
    "usa un git push normal; el pre-push nativo debe ejecutarse."
fi

printf '%s\n' "$analysis" | grep -qx 'PUSH' || exit 0

cd "${CLAUDE_PROJECT_DIR:-$(cd "$(dirname "$0")/../.." && pwd)}" || exit 0
git rev-parse --is-inside-work-tree >/dev/null 2>&1 || exit 0

if [ "$(git config --get core.hooksPath 2>/dev/null)" != ".githooks" ]; then
  block "La barrera nativa no esta activa (core.hooksPath no apunta a .githooks)." \
    "ejecuta: git config core.hooksPath .githooks"
fi

if [ -n "$(git status --porcelain 2>/dev/null)" ]; then
  block "Hay cambios sin commit; lo revisado debe ser exactamente lo que se empuja." \
    "haz commit de los cambios y ejecuta /pre-push-review."
fi

stamp="$(git rev-parse --git-path claude-review-approved)"
head_sha="$(git rev-parse HEAD 2>/dev/null || true)"
if [ ! -f "$stamp" ] || [ "$(head -n 1 "$stamp" 2>/dev/null)" != "$head_sha" ]; then
  block "El commit ${head_sha:0:12} no tiene la aprobacion del revisor security-quality-reviewer." \
    "ejecuta /pre-push-review y vuelve a intentar el push."
fi

exit 0
