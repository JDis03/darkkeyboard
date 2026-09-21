## 2026-09-19 16:19 — DarkKeyboard
**Summary**: Arreglado el bug reportado de "la sugerencia se pone aparte de lo ya escrito". Investigando resultaron ser tres defectos con el mismo sintoma: (A) causa raiz, updateSuggestions() no tenia rama else, asi que con 0 resultados la barra quedaba mostrando sugerencias del estado anterior -- se destapa al apretar espacio porque la prediccion de proxima palabra viene vacia para usuarios nuevos; (B) Enter no limpiaba la barra y la deteccion de palabra parcial solo miraba endsWith(" ") + trimEnd(), comiendose el \n y parte de la palabra anterior; (C) ventana de carrera async. Fix: barra sincronizada siempre incluido vacio, limpieza en Enter, deteccion extraida a SuggestionTarget.partialWordBefore (funcion pura, elimina la duplicacion con criterios distintos que originaba el bug) y guard de obsolescencia asimetrico. Detecte y corregi un problema de diseno en mi propia primera version del guard: la igualdad estricta producia taps muertos legitimos, lo restringi a la unica direccion destructiva. Sobre Gboard: no pude extraer su politica de commit de candidatos del APK decompilado (ofuscado, solo plumbing de InputConnection) y lo deje explicitamente como no verificado en vez de inventarlo. Commit ebef68c.
**Verified**: ./init.sh BUILD SUCCESSFUL; 211/211 tests pasan (197 previos + 14 nuevos en SuggestionTargetTest), 0 fallos, 0 errores; diff y mensaje del commit verificados post-commit con git show --stat y git log; working tree limpio
**Completed**: none
---
## 2026-09-17 22:40 — DarkKeyboard
**Summary**: Corregida la race de cierre del TFLite Interpreter en DarkIME2.onDestroy(): el close() ahora se encola con runBlocking(inferDispatcher) en vez de correr sin relación con el dispatcher single-thread de inferencia, garantizando orden FIFO sin mutex explícito, con withTimeoutOrNull(2s) como red de seguridad. Agregado test de regresión InferDispatcherCloseOrderingTest validando el invariante con el mismo tipo de dispatcher real. Nota: tuve un error de shell (backticks interpretados como sustitución de comando) que corrompió el mensaje del primer commit; lo detecté verificando el mensaje post-commit y lo corregí con --amend antes de cerrar. Commit final ac4ae64.
**Verified**: ./init.sh BUILD SUCCESSFUL; 197/197 tests pasan (196 previos + 1 nuevo), 0 fallos, 0 errores; diff y mensaje del commit verificados post-amend con git show --stat y git log
**Completed**: none
---
## 2026-09-17 22:30 — DarkKeyboard
**Summary**: Corregido hallazgo de seguridad medio: android:allowBackup sin declarar dejaba personal_dictionary y dict_engine_prefs (historial de tecleo) sin restricción en Auto Backup. Investigué primero qué era realmente sensible (leí PersonalDictionary.kt) antes de decidir. En vez de allowBackup=false a secas, agregué backup_rules.xml (API 23-30) y data_extraction_rules.xml (API 31+) excluyendo personal_dictionary.xml, dict_engine_prefs.xml, models/ y cache/logs/, preservando el backup de las preferencias de configuración no sensibles. Verifiqué el manifest mergeado post-build. Commit 0f7c6bd.
**Verified**: ./init.sh BUILD SUCCESSFUL; 196/196 tests sin regresión; manifest mergeado inspeccionado directamente con grep para confirmar que fullBackupContent y dataExtractionRules quedaron aplicados con los valores correctos
**Completed**: none
---
## 2026-09-13 13:54 — DarkKeyboard
**Summary**: Corregido hallazgo de seguridad alta: ModelDownloader.verifyChecksum() nunca se llamaba, el modelo T5 de 34MB se cargaba sin verificar integridad. Confirmé primero (leyendo ml_pipeline/train_model.py) que EXPECTED_CHECKSUM es legítimo/auto-generado antes de confiar en él. Conectado en dos puntos: ModelDownloader.download() (feedback inmediato al usuario) y TFLiteReRanker.initialize() (garantía real, cubre modelos ya en disco de antes del fix). Documentado explícitamente que spiece.model queda sin checksum de referencia (no hay valor real disponible, no se fingió cobertura). Agregado ModelDownloaderChecksumTest.kt (6 tests JVM puros). Commit f62da40.
**Verified**: ./init.sh BUILD SUCCESSFUL; 196/196 tests pasan (190 previos + 6 nuevos), 0 fallos, 0 errores; SHA256 de referencia en los tests verificado independientemente con sha256sum y python hashlib antes de hardcodearlo
**Completed**: none
---
## 2026-09-13 13:44 — DarkKeyboard
**Summary**: Auditoría de seguridad/estabilidad/rendimiento del proyecto completa. Corregido el hallazgo crítico: DarkIME2 loguéaba contenido tecleado en texto plano a disco (23 call-sites en DarkIME2/AutocorrectEngine/DictSuggestionEngine, incluyendo passwords vía handleKey's charLabel), con un botón de 'Share Log' que lo exponía a cualquier app. Redactados todos los call-sites a longitudes/metadata; agregado FileLoggingTree.sensitiveModeActive como defensa en profundidad para campos sensibles. Commit 30cae1b. Otros 5 hallazgos de la auditoría (checksum T5 no verificado, allowBackup sin declarar, race de cierre TFLite, mapas sin límite, allocations en onDraw) quedaron registrados como TODOs pendientes para sesiones futuras.
**Verified**: ./init.sh BUILD SUCCESSFUL; 190/190 tests pasan sin regresiones; grep manual confirma cero interpolaciones de contenido tecleado (char/word/typed/composing) en las llamadas Timber de los 3 archivos modificados
**Completed**: none
---
## 2026-09-19 (2) — DarkKeyboard
**Summary**: Corregido el bug reportado: `Ctrl+1` solo escribía `1`. Investigando el handler de `DarkIME2` confirmé que la rama `ctrl || alt` solo convertía `a-z` y espacio a un `KeyEvent`; cualquier otro ASCII, incluido `1`, caía en `ic.commitText(char, 1)`. Eso inserta texto literal y descarta Ctrl, por lo que nunca podía llegar un atajo al editor. Extraje `ModifiedKeyCodeMapper.fromAscii` (puro y testeable) para centralizar el mapeo: conserva letras y espacio, y agrega `0-9` → `KEYCODE_0..KEYCODE_9`. El envío existente `sendModifiedKeyDownUp()` ya era correcto — manda Ctrl key-down/up y `META_CTRL_ON | META_CTRL_LEFT_ON` — así que ahora recibe `KEYCODE_1` y el editor ve Ctrl+1 real. Dejé la puntuación no mapeada en el fallback anterior de `commitText`; no inventé atajos fuera del bug reportado. Intenté consultar la referencia actual de Android con Context7 y luego el sitio oficial para confirmar el contrato de `KeyEvent`, pero Context7 no tiene Android framework core y developer.android.com agotó el timeout; el cambio se basó en el uso de `KeyEvent.KEYCODE_A` ya existente en el mismo handler y se cubrió con tests.
**Verified**: ./init.sh BUILD SUCCESSFUL; 215/215 tests pasan (211 previos + 4 nuevos), 0 fallos, 0 errores
**Completed**: none
---
## 2026-09-19 — DarkKeyboard
**Summary**: Arreglado el bug reportado por el usuario: tocar una sugerencia la insertaba aparte de lo ya escrito. Investigando resultó ser **tres defectos distintos con el mismo síntoma**. (A) Causa raíz: `updateSuggestions()` hacía `if (results.isNotEmpty()) setSuggestions(...)` **sin rama else**, así que con 0 resultados la barra quedaba mostrando las sugerencias del estado anterior. Se destapa justo al apretar espacio, porque la predicción de próxima palabra suele venir vacía (los bigramas arrancan vacíos para un usuario nuevo — es el TODO #751 que ya teníamos anotado): la barra seguía ofreciendo el completado de la palabra ya terminada, y al tocarlo no había nada que reemplazar → `hol` + tocar `hola` = `hol hola`. (B) `KEYCODE_ENTER` no llamaba a `updateSuggestions()` ni limpiaba la barra, y la detección de palabra parcial preguntaba solo por `endsWith(" ")` y después hacía `trimEnd()`: con el cursor tras un salto de línea tomaba la palabra de la línea ANTERIOR como "en curso", y `deleteSurroundingText` se comía el `\n` más parte de esa palabra (`hola\n` + tocar `hola` = `hhola`). (C) Ventana de carrera: entre que cambia el texto y llega el resultado async (debounce 50ms + inferencia) la barra muestra resultados del estado viejo. Fix: la barra se sincroniza **siempre** con el resultado, incluido el vacío; limpieza explícita en Enter; detección de palabra parcial extraída a `SuggestionTarget.partialWordBefore` (`takeLastWhile { !it.isWhitespace() }` — trata cualquier blanco como fin de palabra y su longitud es exactamente los chars a borrar), eliminando la duplicación con criterios distintos que originaba el bug; y guard de obsolescencia `SuggestionTarget.isStale`. **Nota de diseño**: la primera versión del guard usaba igualdad estricta de tipo de slot, y al revisar el comportamiento antes de cerrar vi que producía taps muertos legítimos (con `hola ` + predicción `mundo` visible, teclear `m` y tocar `mundo` es correcto y lo descartaba); lo hice asimétrico, descartando solo la dirección destructiva. Sobre Gboard: tengo el APK decompilado en `referencia/gboard-decompiled` pero **no pude extraer su política de commit de candidatos** — está ofuscada y lo que hay (`lmv.java`, `lnk.java`) es solo plumbing sobre `InputConnection`; no lo doy por verificado. Sí es relevante que Gboard rara vez cae en esto porque su LM preentrenado casi nunca deja la barra vacía, que es justo el agujero que a nosotros nos lo destapa.
**Verified**: ./init.sh BUILD SUCCESSFUL; 211/211 tests pasan (197 previos + 14 nuevos), 0 fallos, 0 errores
**Completed**: none
---
## 2026-09-17 (2) — DarkKeyboard
**Summary**: Corregido el último hallazgo de severidad media de la review de estabilidad: `DarkIME2.onDestroy()` llamaba a `suggestionEngine.close()` (cierra el `Interpreter` nativo de TFLite) sin ninguna relación con `inferDispatcher`, el dispatcher single-thread donde corren las inferencias T5. `suggestionJob?.cancel()` no interrumpe una llamada nativa bloqueante (`interp.run()`) ya en curso — la cancelación de coroutines es cooperativa, no preemptiva — así que cerrar el intérprete justo mientras una inferencia seguía corriendo era undefined behavior nativo (riesgo real de crash si el usuario cierra/cambia de IME justo después de escribir). Investigué `DictSuggestionEngine.close()`/`TFLiteReRanker.close()` primero (ambos no-suspend, seguros de llamar desde cualquier hilo) antes de diseñar el fix: en vez de agregar un `Mutex` explícito o intentar trackear/esperar el `suggestionJob` (que solo representa la corrutina de *scheduling* con su debounce, no el trabajo real de inferencia dentro de `withContext(inferDispatcher)` — cancelarlo o esperarlo no garantiza que la llamada nativa de abajo haya terminado), aproveché que `inferDispatcher` YA es `Dispatchers.IO.limitedParallelism(1)` (un solo hilo, FIFO estricto por construcción): encolar el `close()` ahí mismo con `runBlocking(inferDispatcher)` garantiza que espera su turno detrás de cualquier inferencia en curso, sin mutex. Agregado `withTimeoutOrNull(2000ms)` como red de seguridad para no bloquear el main thread indefinidamente en un caso patológico (nunca debería pasar con este modelo, es defensa adicional). Escribí un test de regresión (`InferDispatcherCloseOrderingTest`) usando el mismo tipo de dispatcher real que producción, con señalización determinística vía `CountDownLatch` (no solo sleeps) para probar el invariante: una tarea encolada en ese dispatcher nunca corre mientras una tarea previa sigue ocupando su único hilo. De paso encontré (sin arreglar, anotado como TODO de baja prioridad) que `DictSuggestionEngine.reRanker` es `by lazy` y `close()` lo accede incondicionalmente — si nunca se llamó `getSuggestions()` en la sesión, esto dispara la inicialización completa del T5 solo para cerrarlo inmediatamente.
**Verified**: ./init.sh BUILD SUCCESSFUL; 197/197 tests pasan (196 previos + 1 nuevo), 0 fallos, 0 errores
**Completed**: none
---
## 2026-09-17 — DarkKeyboard
**Summary**: Corregido el hallazgo medio de la review: `android:allowBackup` no estaba declarado en el manifest (default `true`, sin reglas de exclusión). Antes de escribir XML, investigué qué datos realmente son sensibles en vez de asumir: leí `PersonalDictionary.kt` (persiste en `SharedPreferences("personal_dictionary")` — vocabulario que el usuario agregó a mano) y confirmé que `dict_engine_prefs` (visto en sesiones anteriores) guarda `userFreqByLang`/`bigramsByLang` serializados — el historial de tecleo real del usuario. Decidí NO usar `allowBackup="false"` a secas porque las preferencias de configuración del teclado (layout, tema, agresividad de autocorrect) no son sensibles y vale la pena preservarlas en un restore — sería una regresión de UX sin beneficio de seguridad. En su lugar agregué `backup_rules.xml` (formato legacy `fullBackupContent`, API 23-30) y `data_extraction_rules.xml` (formato nuevo, API 31+, cubre cloud-backup Y transferencia dispositivo-a-dispositivo por separado) excluyendo: `personal_dictionary.xml`, `dict_engine_prefs.xml`, `models/` (modelo T5 descargado — dominio `external` Y `file`, porque `ModelDownloader.modelsDir()` cae a `filesDir` si el almacenamiento externo no está disponible), y `cache/logs/`. Sobre este último: intenté verificar en la documentación oficial de Android si `cacheDir` ya está excluido por defecto del Auto Backup (no pude confirmarlo con certeza — `developer.android.com` no respondió esta sesión, tanto por WebFetch como reintentando dos veces), así que lo excluí explícitamente de todos modos como defensa en profundidad en vez de asumir el comportamiento implícito de la plataforma sin poder verificarlo. Verifiqué el manifest ya mergeado post-build con grep para confirmar que ambos atributos quedaron aplicados correctamente con los valores esperados.
**Verified**: ./init.sh BUILD SUCCESSFUL; 196/196 tests sin regresión (cambio de manifest/XML puro, sin lógica Kotlin); manifest mergeado inspeccionado directamente (`app/build/intermediates/packaged_manifests/debug/processDebugManifestForPackage/AndroidManifest.xml`)
**Completed**: none
---
## 2026-09-13 (3) — DarkKeyboard
**Summary**: Corregido el hallazgo de severidad alta de la review anterior: `ModelDownloader.verifyChecksum()` (SHA256 vs `EXPECTED_CHECKSUM`) estaba completamente implementado pero jamás se llamaba — el .tflite de 34MB del T5 encoder se cargaba directo en el `Interpreter` sin verificar integridad. Antes de tocar nada, confirmé leyendo `ml_pipeline/train_model.py` que `EXPECTED_CHECKSUM` SÍ es confiable (se genera y escribe automáticamente en `ModelDownloader.kt` en cada export real del modelo, no es un valor inventado/desactualizado) — también confirmé que NO existe un checksum de referencia para `spiece.model` en ningún lado del pipeline, así que ese archivo queda fuera de este fix (TODO de seguimiento agregado, documentado explícitamente en vez de dar por cubierto). Conectado el checksum en DOS puntos independientes: (1) `ModelDownloader.download()` vía una función local `verifyAndFinish()` que corre en background tras CUALQUIER camino que llegue a `completed==FILES.size` (tanto descarga fresca vía DownloadManager como el caso "el archivo ya estaba en disco"), borrando el archivo y reportando error si no matchea; (2) `TFLiteReRanker.initialize()`, justo antes de mapear el archivo al `Interpreter` nativo — esta es la garantía real, cubre también modelos que ya estaban en disco de sesiones anteriores a este fix, sin importar cómo llegaron ahí. Trade-off aceptado y documentado: el archivo se hashea dos veces en el caso común (recién descargado + primer uso en la misma sesión) — se priorizó la garantía de "nunca cargar sin verificar" sobre evitar esa I/O redundante única. Agregado `ModelDownloaderChecksumTest.kt` (6 tests JVM puros, sin Robolectric — `checksum()` no depende de Context) validando el cálculo SHA256 contra valores de referencia verificados independientemente (sha256sum + python hashlib), determinismo, detección de manipulación/corrupción, archivo inexistente, y formato de `EXPECTED_CHECKSUM` vía reflexión.
**Verified**: ./init.sh BUILD SUCCESSFUL; 196/196 tests pasan (190 previos + 6 nuevos), 0 fallos, 0 errores
**Completed**: none
---
## 2026-09-13 (2) — DarkKeyboard
**Summary**: Review de seguridad/estabilidad/rendimiento (sin cambios de código) reveló que DarkIME2 funcionaba, sin intención, como un keylogger persistente: FileLoggingTree se plantaba incondicionalmente (sin gate de BuildConfig.DEBUG) y capturaba TODOS los niveles de Timber a disco (cacheDir/logs, 5 archivos x 5MB), incluyendo 23 call-sites que interpolaban directamente el caracter tecleado (`handleKey`'s `code`/`charLabel`, que revela el ASCII de CUALQUIER tecla incluso en campos de contraseña ya que AppInputProfile solo bloquea sugerencias/autocorrect ahí, no el logging), palabras compuestas/corregidas y hasta 20 caracteres de texto antes/después del cursor (DarkIME2, AutocorrectEngine, DictSuggestionEngine). SettingsActivity además tiene botones "Share Log"/"Share All" que mandan esos logs vía FileProvider+ACTION_SEND a cualquier app. Fix: redactados los 23 call-sites (se loguean longitudes/metadata, nunca contenido); agregado flag `FileLoggingTree.sensitiveModeActive` (defensa en profundidad) que DarkIME2.onStartInput() activa cuando `profile.mode == DIRECT` (cubre password/PIN/numérico/URI/email/etc.) y que bloquea toda escritura a disco mientras el campo activo sea sensible, por si algún log futuro se agrega por error. Se registraron 5 hallazgos adicionales de la review (checksum de modelo T5 nunca verificado, allowBackup sin declarar, race de cierre de TFLite Interpreter en onDestroy, crecimiento sin límite de bigramsByLang/userFreqByLang, allocations de Paint/Path en onDraw) como TODOs en memoria para sesiones futuras — no corregidos en esta sesión (scope: una sola feature por sesión).
**Verified**: ./init.sh BUILD SUCCESSFUL; 190/190 tests pasan (sin regresiones, no se agregaron tests nuevos — cambio es solo de logging, no de lógica); verificación manual por grep de que no queda ninguna interpolación de char/word/typed/composing en llamadas Timber de los 3 archivos tocados
**Completed**: none
---
## 2026-09-13 06:39 — DarkKeyboard
**Summary**: Mejorado el T5 encoder re-ranker (confirmado activo por el usuario): TFLiteReRanker.rerank() ya no descarta el orden de Fase 1+2 (frecuencia+bigram+historial) — ahora lo fusiona con el ranking T5 vía Reciprocal Rank Fusion (k=60, W_PHASE12=0.65/W_T5=0.35), evitando que la señal semántica más débil de T5 invierta un ranking estadístico confiable. Agregado cache LRU de embeddings por palabra (300 entradas). fuseRankings() extraída como función pura testable. Commit 29f1fde.
**Verified**: ./init.sh BUILD SUCCESSFUL; 190/190 tests pasan (182 previos + 8 nuevos TFLiteReRankerFusionTest), 0 fallos, 0 errores
**Completed**: none
---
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
