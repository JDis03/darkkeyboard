# Gboard 18 — Arquitectura del Motor y Análisis REA

**Fecha:** 28 de octubre de 2026  
**Dispositivo origen:** Xiaomi 25069PTEBG (Android 16 / API 36)  
**Versión de Gboard:** `18.4.1.985164140-release-arm64-v8a` (VersionCode `176027078`)  
**APK analizado:** `/home/dark/Project/darkkeyboard/referencia/com.google.android.inputmethod.latin_18.4.1.985164140-release-arm64-v8a.apk`  
**SHA-256:** `3310fd5d99de638b3350b0bfe7634ff303372f05ecae6d296a6568417be8e6ad` (88 MB)  
**Herramientas:** REA (Reverse-Engineer Anything) + JADX 1.5.6 + ELF Symbols Analysis  

---

## 1. Resumen Ejecutivo de la Arquitectura

Gboard no es un teclado puramente Java/Kotlin; es una **cáscara Android UI delgada conectada a un motor nativo C++ de 33 MB** (`libintegrated_shared_object.so`):

```
┌────────────────────────────────────────────────────────┐
│               Android InputMethodService               │
│               com.android.inputmethod.latin.LatinIME    │
└───────────────────────────┬────────────────────────────┘
                            │ JNI
┌───────────────────────────▼────────────────────────────┐
│                    Delight 5 Decoder                   │
│          (com.google.android.keyboard.client.delight5) │
├────────────────────────────────────────────────────────┤
│ • Spatial Model: Centros gaussianos de toque por tecla │
│ • Beam Search FST: Trie de palabras y n-gramas         │
│ • HMM Gesture Decoder: Decodificador continuo de swipe │
│ • Aho-Corasick Automaton: Filtro de palabras en O(N)   │
│ • CorrectionsController: Aprendizaje local del usuario │
├────────────────────────────────────────────────────────┤
│                 On-Device ML & Embeddings              │
│ • MobileBERT (TFLite): Clasificador de intenciones     │
│ • Gemma ODML: Generación y reescritura de texto local  │
│ • ScaM Vector Search: Búsqueda semántica de emojis     │
│ • Grammar Checker: Corrección gramatical en C++        │
└────────────────────────────────────────────────────────┘
```

---

## 2. Motor de Escritura: Delight 5 (`jni_delight5decoder`)

El núcleo de predicción, autocompletado y autocorrección de Gboard se llama internamente **Delight 5**.

- **Clase puente Java:** `com.google.android.keyboard.client.delight5.JniUtil`
- **Biblioteca:** `libintegrated_shared_object.so` (monolítica C++ de 32.8 MB)
- **Función de arranque nativa:**
  ```java
  private static native int init(byte[] crashDir, boolean enablePerfettoNativeTracing, boolean enableLifecycleManagement);
  ```
- **Mecanismo:**
  1. Carga `jni_delight5decoder` mediante `NativeLibHelper`.
  2. Inicializa tracing de bajo nivel con Perfetto para medir latencia de cada pulsación con precisión de microsegundos.
  3. Ejecuta el decodificador de palabras con búsqueda por haz (*beam search*) evaluando dos probabilidades:
     - **Probabilidad espacial $P(T|W)$:** Qué tan cerca cayó el punto de toque del centro ideal de cada tecla (modelo espacial gaussiano).
     - **Probabilidad lingüística $P(W)$:** Frecuencia del n-grama según el diccionario y el modelo de lenguaje del usuario.

---

## 3. Swipe / Gesto: Decodificador HMM

Para la escritura por deslizamiento (gesto), Gboard combina Delight con un decodificador basado en **Modelos Ocultos de Markov (HMM)**:

- **Símbolos nativos JNI observados:**
  - `Java_com_google_android_apps_inputmethod_libs_hmm_EngineFactory_initJNI`
  - `Java_com_google_android_apps_inputmethod_libs_hmmgesture_JniUtil_initJNI`
- **Funcionamiento:**
  - Captura la trayectoria continua de puntos `(x, y, t)` en el `MotionEvent`.
  - Mapea la curva contra las transiciones de estados del autómata HMM para generar un grafo de palabras candidatas ordenado por probabilidad.

---

## 4. Filtro de Palabras y Diccionario: Algoritmo Aho-Corasick

Un hallazgo crítico para DarkKeyboard / HeliBoard: Gboard **no** usa `Set.contains` ni bucles lineales para chequear palabras o censura:

- **Clase JNI:** `com.google.android.apps.inputmethod.libs.badwordchecker.AhoCorasickBadWordChecker`
- **Métodos nativos:**
  - `nativeLoadFromFile(String path)`
  - `nativeHasBadWord(String text)`
  - `nativeFindBadWords(String text)`
- **¿Por qué Aho-Corasick?**
  - Es un autómata que permite buscar **múltiples palabras simultáneamente en tiempo lineal $O(N)$** respecto a la longitud del texto, independientemente de si el diccionario tiene 1.000 o 100.000 palabras prohibidas.
  - Ideal para implementar en DarkKeyboard un filtro ultrarrápido sin impacto en la latencia de tipeo.

---

## 5. Correcciones Dinámicas y Aprendizaje Local

Gboard no solo consulta un diccionario estático; aprende de los rechazos del usuario:

- **Controlador:** `com.google.android.apps.inputmethod.libs.nga.impl.corrections.CorrectionsControllerNative`
- **Métodos nativos:**
  - `nativeOnInputContextSnapshot(...)` — Toma capturas del contexto alrededor del cursor (`EditorInfo`, `CursorAnchorInfo`).
  - `nativeGetNewlyLearnedCorrections(...)` — Detecta cuando el usuario borra una autocorrección y vuelve a escribir su palabra original (feedback negativo).
  - `nativeLoadPersistedCorrections(...)` — Carga en memoria las correcciones personalizadas aprendidas.

---

## 6. IA en Dispositivo (On-Device ML) en Gboard 18

Gboard 18 incorpora modelos de Machine Learning avanzados que corren 100% en el chip local:

1. **Gemma ODML (Small LLM):**
   - JNI: `com.google.android.apps.inputmethod.libs.ondevicesmallllm.impl.GemmaOdmlWrapper`
   - Métodos: `nativeCreate`, `nativePrepare`, `nativeGenerateResponse`, `nativeUnload`
   - Uso: Reescritura conversacional, cambio de tono y respuestas sugeridas.
2. **MobileBERT (TFLite):**
   - JNI: `com.google.android.apps.inputmethod.libs.genaivoice.smartedit.MobileBertIntentClassifier`
   - Uso: Clasificación de intención en voz y edición inteligente (*Smart Edit*).
3. **Búsqueda Vectorial ScaM (Google Scalable Nearest Neighbors):**
   - Bibliotecas: `libscam_partition.so`, `libscam_scorer.so`
   - Clase: `com.google.android.apps.inputmethod.libs.expression.emojisearch.EmojiSearchJniImpl`
   - Uso: Búsqueda semántica de emojis y stickers mediante embeddings vectoriales (ej. escribir "felicidad" encuentra 😊 aunque no tenga esa palabra exacta en su tag).
4. **Grammar Checker nativo:**
   - Biblioteca: `libgrammar-checker_jni.so`
   - JNI: `GrammarChecker_nativeSuggestCorrections`

---

## 7. Distribución Dinámica de Modelos: Superpacks

Para evitar que el APK base pese 500 MB:
- Gboard descarga los diccionarios de idiomas, pesos TFLite y modelos de voz bajo demanda usando **Superpacks**:
  - `SuperpacksForegroundTaskService`
  - `SuperpacksBackgroundJobService`
- Los archivos se descargan en paquetes versionados en `files/superpacks` y se montan directamente en el motor C++ (`Delight5Decoder.loadLanguageModel`).

---

## 8. Lecciones Aplicables a DarkKeyboard / HeliBoard

| Feature | Implementación Gboard | Recomendación para DarkKeyboard |
|---------|----------------------|---------------------------------|
| **Detección de Palabras** | Autómata Aho-Corasick C++ | Implementar Aho-Corasick en Kotlin para filtros y diccionarios de prefijos. |
| **Pulsación / Hitbox** | Modelo espacial probabilístico | Usar hitboxes ponderados por distancia al centro de la tecla en lugar de bounding boxes rígidos. |
| **Aprendizaje de usuario** | `CorrectionsController` con snapshots de cursor | Escuchar `onUpdateSelection` y registrar cuándo el usuario deshace una sugerencia para bajarle el peso en la DB de palabras del usuario. |
| **Autofill moderno** | `InlineSuggestionsRequest` (Android 11+) | Soportar chips inline en la barra superior para contraseñas de Bitwarden/Keepass/Gboard sin tapar el teclado. |
| **Búsqueda de Emoji** | Índices precomputados / ScaM | Unificar tabla de sinónimos de emojis precalculada en JSON/Protobuf para búsqueda instantánea. |
