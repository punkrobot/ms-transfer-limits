---
name: pre-push-review
description: Revisa el commit actual antes de empujarlo. Corre el quality gate y luego el subagente security-quality-reviewer sobre los archivos cambiados, y reporta el veredicto. Úsalo antes de cada git push, o cuando se pida una revisión de calidad y seguridad del trabajo hecho. No ejecuta git push.
---

# Revisión previa al push

Este skill revisa; no empuja. El `git push` es un paso aparte que hace la persona o que se le pide de forma explícita, y que custodian los hooks.

## Pasos

1. **Exige árbol limpio.** Ejecuta `git status --porcelain`. Si imprime algo, detente y pide hacer commit primero: lo revisado debe ser exactamente lo que se va a empujar.

2. **Corre el gate.** Ejecuta `./scripts/quality-gate.sh`. Si falla, detente, muestra el resumen que imprime y corrige la causa. No sigas al revisor con el gate en rojo: sería gastar tokens en código que ya se sabe que no pasa.

3. **Lista los archivos cambiados.** Usa el primero de estos comandos que funcione:
   - `git diff --name-only @{upstream}..HEAD`
   - `git ls-files` (primer push, cuando aún no hay upstream)

4. **Invoca al subagente `security-quality-reviewer`.** Pásale en el prompt la lista de archivos del paso 3 y pídele revisarlos. No le resumas el código ni le digas qué conclusión esperas.

5. **Reporta el veredicto.** Muestra los hallazgos tal como los devolvió y la línea final `DECISION: APPROVE` o `DECISION: BLOCK`.
   - Con `BLOCK`: corrige los hallazgos, haz commit y vuelve a ejecutar este skill desde el paso 1.
   - Con `APPROVE`: informa que el commit quedó aprobado y que ya se puede hacer `git push`.

## Lo que este skill no hace

- **No ejecuta `git push`.**
- **No escribe el sello de aprobación.** Lo escribe el hook `SubagentStop` (`.claude/hooks/record-review.sh`) cuando el revisor termina en `DECISION: APPROVE`. No crees ni edites `.git/claude-review-approved` a mano.
- **No modifica el veredicto del revisor** ni lo vuelve a invocar para obtener otro resultado sin haber cambiado el código.

## Si el push se bloquea después

El hook `PreToolUse` y el `pre-push` nativo explican el motivo en su salida. Los casos habituales son un commit nuevo después de la revisión (el sello es de otro SHA) o cambios sin commit. En ambos, vuelve al paso 1.
