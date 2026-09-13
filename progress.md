## 2026-09-10 12:41 — DarkKeyboard
**Summary**: Encontrado y corregido bug crítico en sugerencias/autocorrect: CompactTrie.findByEditDistance() cortaba el escaneo tras 2000 palabras del array alfabético (de 8013), dejando inalcanzable el 75% del diccionario (letras e-z) para cualquier corrección de typo, tanto en la barra de sugerencias como en autocorrect. Verificado por trazado de código (DarkIME2.kt L579/L1052) y simulación del orden real de Kotlin. Reemplazado por binary-search a rangos alfabéticos de letras QWERTY-compatibles. Agregado CompactTrieTest.kt (10 tests nuevos). Commit 3853fb2.
**Verified**: ./init.sh BUILD SUCCESSFUL; 182/182 tests pasan (172 previos + 10 nuevos), 0 fallos, 0 errores
**Completed**: none
---
## 2026-09-10 (2) — DarkKeyboard
**Summary**: Mejorado el T5 encoder re-ranker (usuario confirmó tenerlo activo/descargado). Antes `TFLiteReRanker.rerank()` descartaba por completo el orden de Fase 1+2 (frecuencia+bigram+historial, señal confiable y afinada) y reordenaba solo por cosine similarity de embeddings T5 mean-pooled — una señal semántica más débil/ruidosa (mide parecido temático, no probabilidad secuencial de "qué palabra sigue"), pudiendo empeorar sugerencias ya buenas. Reemplazado por Reciprocal Rank Fusion (RRF, k=60, W_PHASE12=0.65 > W_T5=0.35): fusiona ambos rankings por posición, no por magnitud (evita problemas de calibración de escala), y solo permite que T5 afine el orden entre candidatos cercanos sin poder invertir una diferencia estadística grande. Extraída la matemática pura a `TFLiteReRanker.fuseRankings()` (internal, sin dependencia de Android/TFLite) para testearla sin Robolectric ni el modelo real de 34MB. Agregado cache LRU de embeddings por palabra (300 entradas) — el embedding de una palabra no depende del contexto y las mismas ~50 palabras funcionales se repiten en casi cada sugerencia; sin sincronización extra porque `getSuggestions()`/`rerank()` ya corren en el `inferDispatcher` single-thread de DarkIME2. Agregado `TFLiteReRankerFusionTest.kt` (8 tests nuevos, verificados a mano con la fórmula RRF antes de escribirlos). Corregida doc stale en `ReRanker.kt` (decía "GPT-2", es T5).
**Verified**: ./init.sh BUILD SUCCESSFUL; 190/190 tests pasan (182 previos + 8 nuevos), 0 fallos
**Completed**: none
---
---
## 2026-09-10 — DarkKeyboard
**Summary**: Bug crítico en sugerencias/autocorrect resuelto. `CompactTrie.findByEditDistance()` (ruta en vivo de `DictSuggestionEngine.getSuggestions()` y `.getAutoCorrectionCandidate()`, confirmado vía DarkIME2.kt L579/L1052) cortaba el escaneo tras evaluar las primeras 2000 palabras del array (ordenado alfabéticamente), dejando ~75% del diccionario (letras e-z, ~6013/8013 palabras ES) matemáticamente inalcanzable para cualquier corrección de typo — verificado simulando el orden real de Kotlin en Python. Reemplazado el escaneo lineal con tope arbitrario por binary-search a los rangos alfabéticos de las letras compatibles (tecleada + vecinas QWERTY), correcto (cubre las 26 letras) y más rápido (no escanea letras incompatibles). Eliminado `firstLetterCompat()` duplicado/muerto en CompactTrie. Agregado `CompactTrieTest.kt` (10 tests nuevos, antes no existía suite dedicada) fijando palabras reales antes inalcanzables (gracias, problema, quiero, siempre, trabajo). TODO registrado para mejorar cold-start de bigrams (predicción de siguiente palabra pobre para usuarios nuevos sin historial).
**Verified**: ./init.sh BUILD SUCCESSFUL; 182/182 tests pasan (172 previos + 10 nuevos CompactTrieTest), 0 fallos
**Completed**: none
---
---
## 2026-08-17 14:34 — DarkKeyboard
**Summary**: Reagrupada R5 de kbd_compact.xml: eliminadas ◁/▷ sueltas que causaban movimientos de cursor accidentales. ▽/△ quedan directas a 10% con popup long-press para laterales (▽→◁, △→▷), Space ampliado a 52%. Kotlin: isPopupKey genérico por popupCharacters, hints de 1 char no-dígito, e interceptación de glifos de flecha en DarkIME2.onText que enruta a handleKey(DPAD_*) con modifierState (preserva shift+flecha). Commit 7b0d8bc + limpieza de metadata Eclipse en 4349391.
**Verified**: ./init.sh BUILD SUCCESSFUL, todos los tests pasan; R5 suma 100% (Tab 10 + Ctrl 10 + . 8 + Space 52 + ▽ 10 + △ 10)
**Completed**: none
---
---
## 2026-08-17 — DarkKeyboard
**Summary**: R5 de kbd_compact.xml reagrupada: eliminadas teclas ◁/▷ sueltas (causaban movimientos de cursor accidentales al escribir). ▽ y △ quedan como teclas directas a 10% con popup long-press para laterales (▽→◁, △→▷), sin isRepeatable (incompatible con popup en ACTION_DOWN). Space ampliado 34%→52%. Cambios Kotlin: isPopupKey() ahora acepta cualquier key con popupCharacters (antes hardcoded a .,?! y dígitos); getHintLabel() muestra hints de 1 char no-dígito (◁/▷ visibles bajo ▽/△); DarkIME2.onText() intercepta glifos ◁▷▽△ y los enruta a handleKey(DPAD_*) con modifierState actual (preserva shift+flecha para selección) en vez de insertar el glifo literal. Fila: Tab 10 + Ctrl 10 + . 8 + Space 52 + ▽ 10 + △ 10 = 100%.
**Verified**: ./init.sh BUILD SUCCESSFUL, todos los tests pasan
**Completed**: none
---
---
## 2026-07-25 18:50 — DarkKeyboard
**Summary**: Ajustes de layout PC Compact (kbd_compact.xml): R4 - eliminado △, ⇧ y ↵ ensanchados a 15%, letras z-m a 10% explícito. R5 - eliminado ?123, . movido entre Ctrl y Space (8%), △ agregado entre ▽ y ▷ (10%). Totales 100% en ambas filas.
**Verified**: Revisión visual del XML aplicado correctamente
**Completed**: none
---
---
## 2026-07-24 09:06 — DarkKeyboard
**Summary**: Multiple-session work. Fixed punctuation bug (composingWord preservation order verified against Gboard decompiled source). Fixed terminal suggestions bug (inputType=0 detection per Gboard kul.java). Added JaCoCo coverage pipeline (Gradle 8.14 → 8.14.5 upgrade fixed gradle/gradle#33389). Extracted PunctuationHandler from 420-line handleKey, added 6 new tests with MockInputConnection. Verified 172/172 tests passing, clean build reproducible, APK generated (44MB). Robolectric coverage shows 0% — documented as known limitation.
**Verified**: ./gradlew clean (BUILD SUCCESSFUL 0.5s), ./gradlew assembleDebug createDebugUnitTestCoverageReport (BUILD SUCCESSFUL 10.97s), 172 tests pass 0 failures, APK 44M generated
**Completed**: none
---
---
## 2026-07-15 06:27 — DarkKeyboard
**Summary**: Final clean-build cycle verifying Gradle 8.14.5 + AGP 8.5.0 JaCoCo coverage pipeline works from scratch. Extracted PunctuationHandler from inline 420-line handleKey, added 6 new tests (172 total, 0 failures). JaCoCo HTML report generated. Robolectric reports 0% due to classloader limitation — documented honestly.
**Verified**: ./gradlew clean assembleDebug createDebugUnitTestCoverageReport (BUILD SUCCESSFUL, 10.97s); 172 tests pass; APK 44MB; coverage HTML at app/build/reports/coverage/test/debug/index.html
**Completed**: H0 (JaCoCo tooling via Gradle 8.14.5 — gradle/gradle#33389 fix), H1 (InputConnectionExtTest), H3/H4 (PunctuationHandlerTest with Mock InputConnection), H5 (PunctuationHandler extraction), H7 (DRY migration to finishAutocorrect extension)
---
## 2026-07-15 05:44 — DarkKeyboard
**Summary**: Fixed terminal suggestions bug by analyzing Gboard source. Discovered terminals send inputType=0 (TYPE_NULL). Gboard blocks suggestions when inputType class is not TYPE_CLASS_TEXT. Added check for inputType=0 before other checks. This fixes terminal detection without needing package name. Clean build successful. All tests passing.
**Verified**: ./gradlew test (BUILD SUCCESSFUL), ./gradlew clean assembleDebug (BUILD SUCCESSFUL)
**Completed**: none
---
---
## 2026-07-15 02:56 — DarkKeyboard
**Summary**: Analyzed Gboard decompiled source to understand terminal suggestion behavior. Discovered Gboard ignores TYPE_TEXT_FLAG_NO_SUGGESTIONS in most apps (whitelist strategy). Adopted same approach: only respect flag in Search/Launcher, show suggestions in terminal like Gboard does. Updated tests. All 162 tests passing. This explains why Gboard shows suggestions in Termux while we didn't.
**Verified**: ./gradlew test (BUILD SUCCESSFUL, 162 tests passed)
**Completed**: none
---
---
## 2026-07-15 02:32 — DarkKeyboard
**Summary**: Fixed two bugs: (1) Punctuation bug - composingWord disappeared when typing symbol (reordered to get composingWord before onFinishComposing). Verified against Gboard decompiled source. (2) Terminal suggestions bug - suggestions appeared in terminal causing text corruption when selected. Added profile.useSuggestions check in updateSuggestions(). All 161 tests passing. Ready for device testing.
**Verified**: ./init.sh (BUILD SUCCESSFUL, 161 tests passed)
**Completed**: none
---
---
## 2026-06-23 11:11 — DarkKeyboard
**Summary**: Fixed critical punctuation bug where composingWord disappeared when typing symbol. Root cause: onFinishComposing() was called before getComposing(). Reordered to get composingWord first, then finishComposingText(), then onFinishComposing(). Verified against Gboard decompiled source (v15.9.1) - confirms finishComposingText() before commitText() pattern. Added test case. All 161 tests passing.
**Verified**: ./init.sh (BUILD SUCCESSFUL, 161 tests passed)
**Completed**: none
---
---
## 2026-06-20 13:49 — DarkKeyboard
**Summary**: Released v1.2.0 with neural autocorrect and multi-language support. Merged feature/typing-improvements to main, updated README with ML features, improved .gitignore, created GitHub release with APK. Fixed WebView composing bug and punctuation handling. Ready for v1.3.0 development (smart typing features).
**Verified**: git status (clean), git push (successful), gh release create (v1.2.0 published)
**Completed**: Group 7: Write integration tests
---
---
## 2026-06-18 23:28 — DarkKeyboard
**Summary**: Implemented suggestion-driven autocorrect feature for DarkKeyboard. Created AutoCorrectionCandidate data model, AutocorrectGuards safety utility, and confidence scoring in DictSuggestionEngine. Wired new autocorrect logic into DarkIME2 with undo support and session-based rejection memory. Added aggressiveness settings (conservative/balanced/aggressive). Deprecated old hint-based autocorrect. All existing tests pass, build successful.
**Verified**: ./gradlew testDebugUnitTest (all tests pass), ./gradlew assembleDebug (build successful)
**Completed**: none
---
---
# Session Progress Log

## Current State

**Last Updated:** YYYY-MM-DD HH:MM
**Session ID:** [optional]
**Active Feature:** [feat-XXX - Feature Name]

## Status

### What's Done

- [x] [Completed item 1]
- [x] [Completed item 2]

### What's In Progress

- [ ] [Current work item]
  - Details: [specific task]
  - Blockers: [if any]

### What's Next

1. [Next action item]
2. [Following action item]

## Blockers / Risks

- [ ] [Blocker 1]: [description, impact]
- [ ] [Risk 1]: [description, mitigation]

## Decisions Made

- **[Decision 1]**: [description]
  - Context: [why this decision was made]
  - Alternatives considered: [what else was discussed]

## Files Modified This Session

- `path/to/file1.ts` - [brief description of change]
- `path/to/file2.ts` - [brief description of change]

## Evidence of Completion

- [ ] Tests pass: `[command and output]`
- [ ] Type check clean: `[command and output]`
- [ ] Manual verification: `[what was tested]`

## Notes for Next Session

[Free-form notes that will help the next session pick up context]
