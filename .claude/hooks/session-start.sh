#!/usr/bin/env bash
# SessionStart: activa la barrera nativa de Git sin pasos manuales.
#
# .githooks/pre-push es el unico hook que corre el quality gate. Para que Git lo use,
# core.hooksPath debe apuntar a .githooks; esta configuracion vive en .git/config y por eso
# no viaja con el clon. Este hook la repone en cada sesion. Nunca bloquea el arranque.
set -uo pipefail

cd "${CLAUDE_PROJECT_DIR:-$(cd "$(dirname "$0")/../.." && pwd)}" || exit 0
git rev-parse --is-inside-work-tree >/dev/null 2>&1 || exit 0

if [ "$(git config --get core.hooksPath 2>/dev/null)" != ".githooks" ]; then
  git config core.hooksPath .githooks
fi
exit 0
