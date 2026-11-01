package org.dark.keyboard.suggestions

import android.content.Context
import android.content.SharedPreferences
import org.dark.keyboard.autocorrect.AutocorrectGuards
import org.dark.keyboard.autocorrect.PersonalDictionary
import timber.log.Timber
import kotlin.math.ln
import kotlin.math.pow

/**
 * Motor de sugerencias multi-idioma con Frequency Overlay.
 *
 * Arquitectura (patrón GBoard/SwiftKey):
 *
 *   Fase 1 — Trie lookup: candidatos por prefijo (corpus freq)
 *   Fase 2 — Frequency Overlay: re-ranking por uso del usuario
 *     score_final = corpus_score * W_CORPUS
 *                 + user_freq_score * W_USER
 *                 + bigram_score * W_BIGRAM
 *
 *   Forgetting curve: frecuencias del usuario decaen con el tiempo
 *   (igual que HeliBoard/AOSP UserHistoryDictionary)
 *
 *   Persistencia: SharedPreferences por idioma
 */
class DictSuggestionEngine(
    private val context: Context,
    private val personalDict: PersonalDictionary? = null
) : SuggestionEngine {

    companion object {

        // Autocorrect confidence scoring thresholds
        const val AUTOCORRECT_SCORE_RATIO_CONSERVATIVE = 5.0f
        const val AUTOCORRECT_SCORE_RATIO_BALANCED = 3.0f
        const val AUTOCORRECT_SCORE_RATIO_AGGRESSIVE = 2.0f
        const val AUTOCORRECT_MIN_FREQ = 5_000
        const val AUTOCORRECT_MAX_EDIT_CONSERVATIVE = 1
        const val AUTOCORRECT_MAX_EDIT_BALANCED = 2
        const val AUTOCORRECT_MAX_EDIT_AGGRESSIVE = 3
        const val AUTOCORRECT_MIN_WORD_LEN = 4

        // Pesos del scoring — Fase 2
        private const val W_CORPUS = 1.0f    // peso del corpus estático
        private const val W_USER   = 8.0f    // peso del historial del usuario
        private const val W_BIGRAM = 15.0f   // peso de bigrams (contexto más fuerte)

        // Forgetting curve: cada 7 días las frecuencias se reducen un 20%
        private const val DECAY_DAYS    = 7L
        private const val DECAY_FACTOR  = 0.80f
        private const val MS_PER_DAY    = 86_400_000L

        private const val MAX_USER_WORDS  = 3000
        private const val MAX_BIGRAM_KEYS = 1000
        private const val MAX_BIGRAM_VALS = 30

        val SUPPORTED_LANGUAGES = linkedMapOf(
            "es" to "dict_es.txt",
            "en" to "dict_en.txt"
        )
        val LANGUAGE_NAMES = mapOf(
            "es" to "ES",
            "en" to "EN"
        )
    }

    override val engineName get() = "Dict+Overlay ($currentLang)"

    private var currentLang = "es"
    private var trie        = CompactTrie(context)
    private val prefs: SharedPreferences =
        context.getSharedPreferences("dict_engine_prefs", Context.MODE_PRIVATE)

    // Autocorrect aggressiveness settings (updated from DarkIME2 based on user preference)
    var autocorrectScoreRatio = AUTOCORRECT_SCORE_RATIO_BALANCED
    var autocorrectMaxEdit = AUTOCORRECT_MAX_EDIT_BALANCED

    // Fase 3: re-ranker opcional (lazy init — no bloquea constructor)
    private val reRanker: ReRanker by lazy {
        try {
            TFLiteReRanker(context).also { it.initialize() }
                .takeIf { it.isAvailable } ?: NoOpReRanker()
        } catch (_: Exception) { NoOpReRanker() }
    }

    // user word frequency: lang → (word → score float con decay)
    private val userFreqByLang = mutableMapOf<String, MutableMap<String, Float>>()

    // bigrams: lang → (prevWord → (nextWord → score float))
    private val bigramsByLang = mutableMapOf<String, MutableMap<String, MutableMap<String, Float>>>()

    // timestamp de último decay por idioma
    private val lastDecayByLang = mutableMapOf<String, Long>()

    // Autocorrect cache (LRU, max 100 entries) - evita recalcular correcciones
    private val autocorrectCache = object : LinkedHashMap<String, AutoCorrectionCandidate>(100, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AutoCorrectionCandidate>?): Boolean {
            return size > 100
        }
    }

    private var isReady = false

    override fun initialize() {
        loadLanguage(currentLang)
        loadPersistedData(currentLang)
    }

    fun switchLanguage(lang: String) {
        if (!SUPPORTED_LANGUAGES.containsKey(lang)) return
        savePersistedData(currentLang)  // guardar antes de cambiar
        currentLang = lang
        loadLanguage(lang)
        loadPersistedData(lang)
        Timber.i("Switched to: $lang")
    }

    fun getCurrentLanguage() = currentLang

    fun nextLanguage(): String {
        val langs = SUPPORTED_LANGUAGES.keys.toList()
        return langs[(langs.indexOf(currentLang) + 1) % langs.size]
    }

    // ---- Sugerencias ----

    override fun getSuggestions(textBeforeCursor: String, maxResults: Int): List<String> {
        if (!isReady || textBeforeCursor.isBlank()) return emptyList()

        applyDecayIfNeeded(currentLang)

        val endsWithSpace = textBeforeCursor.endsWith(" ")
        val words     = textBeforeCursor.trimEnd().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val partial   = if (endsWithSpace) "" else words.lastOrNull()?.lowercase() ?: ""
        val prevWord  = when {
            endsWithSpace        -> words.lastOrNull()?.lowercase()
            words.size >= 2      -> words[words.size - 2].lowercase()
            else                 -> null
        }

        val scores = mutableMapOf<String, Float>()

        // === Fase 1: candidatos del trie (corpus) ===
        if (partial.isNotEmpty()) {
            // 1a. Prefijo exacto (completions)
            trie.lookup(partial, maxResults = 12).forEach { entry ->
                scores[entry.word] = (scores[entry.word] ?: 0f) + entry.freq / 255f * W_CORPUS
            }

            // 1b. Edit distance (correcciones ortográficas)
            // Solo si la palabra no está en el diccionario y tiene ≥3 chars
            val hasPrefixMatches = trie.lookup(partial, maxResults = 1).isNotEmpty()
            if (!hasPrefixMatches && partial.length >= 3) {
                trie.findByEditDistance(partial, maxDist = 2, maxResults = 10)
                    .forEach { entry ->
                        // Boost: correcciones tienen más peso que completions normales
                        scores[entry.word] = (scores[entry.word] ?: 0f) + entry.freq / 255f * W_CORPUS * 1.5f
                    }
            }
        }

        // === Fase 2: Frequency Overlay ===

        // 2a. Boost por user frequency (palabras que el usuario escribe seguido)
        val uf = userFreq()
        if (partial.isNotEmpty()) {
            uf.forEach { (word, score) ->
                if (word.startsWith(partial) && word != partial) {
                    // boost proporcional: palabras del usuario suben en el ranking
                    val boost = ln(1f + score) * W_USER
                    scores[word] = (scores[word] ?: 0f) + boost
                }
            }
        }

        // 2b. Bigram boost (predicción de siguiente palabra)
        if (prevWord != null) {
            bigrams()[prevWord]?.forEach { (nextWord, score) ->
                val bigramBoost = score * W_BIGRAM
                if (endsWithSpace || nextWord.startsWith(partial)) {
                    scores[nextWord] = (scores[nextWord] ?: 0f) + bigramBoost
                }
            }
        }

        // === Construir resultado final ===
        // Fase 1+2: top-20 candidatos ordenados por score
        val seen = mutableSetOf<String>()
        val candidates = scores.entries
            .sortedByDescending { it.value }
            .mapNotNull { (word, _) ->
                val display = if (partial.isNotEmpty() && partial[0].isLowerCase()) {
                    word.lowercase()
                } else word
                display.takeIf { it.length >= 2 && it != partial && seen.add(it) }
            }
            .take(20) // top-20 para el re-ranker

        // Fase 3: re-ranking contextual (GPT-2 si disponible, NoOp si no)
        val reranked = reRanker.rerank(candidates, textBeforeCursor)

        return reranked.take(maxResults)
    }

    // ---- Aprendizaje ----

    override fun onSuggestionAccepted(suggestion: String, context: String, session: LearningSession) {
        learnFromText("$context $suggestion", session)
    }

    /**
     * Aprende de cualquier texto escrito por el usuario.
     * Llamar al completar una frase (Enter, sugerencia aceptada).
     */
    override fun learnFromText(text: String, session: LearningSession) {
        session.ifAllowed {
            val words = text.lowercase()
                .split(Regex("[\\s.,!?;:\"']+"))
                .filter { it.length >= 2 && it.all { c -> c.isLetter() } }

            val uf = userFreq()
            val bg = bigrams()

            words.forEach { word ->
                uf[word] = (uf[word] ?: 0f) + 1f
            }

            for (i in 0 until words.size - 1) {
                val prev = words[i]
                val next = words[i + 1]
                val bigramMap = bg.getOrPut(prev) { mutableMapOf() }
                bigramMap[next] = (bigramMap[next] ?: 0f) + 1f
                // Limitar bigrams por key
                if (bigramMap.size > MAX_BIGRAM_VALS) {
                    val minKey = bigramMap.minByOrNull { it.value }?.key
                    if (minKey != null) bigramMap.remove(minKey)
                }
            }

            // Limitar user freq size
            if (uf.size > MAX_USER_WORDS) {
                val minKey = uf.minByOrNull { it.value }?.key
                if (minKey != null) uf.remove(minKey)
            }

            // Limitar bigram keys size
            if (bg.size > MAX_BIGRAM_KEYS) {
                val minKey = bg.minByOrNull { it.value.values.sum() }?.key
                if (minKey != null) bg.remove(minKey)
            }
        }
    }

    // ---- Forgetting curve ----

    /**
     * Aplica el decaimiento de frecuencias si han pasado DECAY_DAYS.
     * Las palabras usadas recientemente decaen menos que las antiguas.
     * Patrón idéntico a AOSP UserHistoryDictionary.
     */
    private fun applyDecayIfNeeded(lang: String) {
        val now = System.currentTimeMillis()
        val last = lastDecayByLang[lang] ?: now.also { lastDecayByLang[lang] = it }
        val daysPassed = (now - last) / MS_PER_DAY
        if (daysPassed < DECAY_DAYS) return

        val factor = DECAY_FACTOR.pow(daysPassed.toFloat() / DECAY_DAYS)
        Timber.d("Applying decay factor=$factor for $lang (${daysPassed}d passed)")

        userFreq().replaceAll { _, v -> v * factor }
        bigrams().values.forEach { bg -> bg.replaceAll { _, v -> v * factor } }

        // Eliminar entradas casi irrelevantes
        userFreq().entries.removeIf { it.value < 0.1f }
        bigrams().values.forEach { bg -> bg.entries.removeIf { it.value < 0.1f } }
        bigrams().entries.removeIf { it.value.isEmpty() }

        lastDecayByLang[lang] = now
        savePersistedData(lang)
    }

    // ---- Persistencia ----

    /**
     * Guarda historial del usuario en SharedPreferences.
     * Formato: "word:score,word:score,..."
     */
    fun savePersistedData(lang: String = currentLang) {
        val uf = userFreqByLang[lang] ?: return
        val bg = bigramsByLang[lang] ?: return

        val ufStr = uf.entries
            .sortedByDescending { it.value }
            .take(500)
            .joinToString(",") { "${it.key}:${it.value}" }

        val bgStr = bg.entries
            .take(200)
            .joinToString(";") { (prev, nexts) ->
                "$prev|" + nexts.entries.take(10).joinToString(",") { "${it.key}:${it.value}" }
            }

        prefs.edit()
            .putString("uf_$lang", ufStr)
            .putString("bg_$lang", bgStr)
            .putLong("decay_$lang", lastDecayByLang[lang] ?: System.currentTimeMillis())
            .apply()

        Timber.d("Saved: ${uf.size} words, ${bg.size} bigrams for $lang")
    }

    private fun loadPersistedData(lang: String) {
        val uf = userFreq()
        val bg = bigrams()

        // Cargar user freq
        prefs.getString("uf_$lang", "")?.split(",")?.forEach { entry ->
            val parts = entry.split(":")
            if (parts.size == 2) {
                val word  = parts[0]
                val score = parts[1].toFloatOrNull() ?: return@forEach
                if (word.isNotBlank() && score > 0f) uf[word] = score
            }
        }

        // Cargar bigrams
        prefs.getString("bg_$lang", "")?.split(";")?.forEach { entry ->
            if (entry.isBlank()) return@forEach
            val parts = entry.split("|")
            if (parts.size == 2) {
                val prev = parts[0]
                val bigramMap = bg.getOrPut(prev) { mutableMapOf() }
                parts[1].split(",").forEach { pair ->
                    val kv = pair.split(":")
                    if (kv.size == 2) {
                        val next  = kv[0]
                        val score = kv[1].toFloatOrNull() ?: return@forEach
                        if (next.isNotBlank() && score > 0f) bigramMap[next] = score
                    }
                }
            }
        }

        lastDecayByLang[lang] = prefs.getLong("decay_$lang", System.currentTimeMillis())
        Timber.i("Loaded: ${uf.size} words, ${bg.size} bigrams for $lang")
    }

    // ---- Helpers ----

    private fun loadLanguage(lang: String) {
        val file = SUPPORTED_LANGUAGES[lang] ?: return
        trie = CompactTrie(context, file)
        trie.load()
        isReady = trie.isReady()
    }

    private fun userFreq() = userFreqByLang.getOrPut(currentLang) { mutableMapOf() }
    private fun bigrams()  = bigramsByLang.getOrPut(currentLang)  { mutableMapOf() }

    // ---- Autocorrection Candidate ----

    override fun getAutoCorrectionCandidate(typedWord: String, textBefore: String): AutoCorrectionCandidate {
        if (!isReady || typedWord.length < AUTOCORRECT_MIN_WORD_LEN) {
            return AutoCorrectionCandidate(typedWord, false, 0f)
        }

        val typed = typedWord.lowercase()
        
        // Check cache first (avoid expensive edit distance search)
        autocorrectCache[typed]?.let {
            Timber.v("Autocorrect: cache hit (len=${typed.length})")
            return it
        }
        
        // Get typed word frequency (0 if not in dict)
        val typedFreq = trie.getFreq(typed)
        
        // Si la palabra existe en el diccionario (cualquier frecuencia), NO corregir
        // Solo corregir typos reales (palabras que NO existen en el diccionario)
        if (typedFreq > 0) {
            Timber.d("Autocorrect: valid word (len=${typed.length}, freq=$typedFreq), no correction")
            val result = AutoCorrectionCandidate(typedWord, false, 0f)
            autocorrectCache[typed] = result
            return result
        }

        // Safety checks via AutocorrectGuards
        personalDict?.let { pd ->
            val context = AutocorrectGuards.AutocorrectContext(
                isTerminalApp = false,  // DarkIME2 will handle terminal detection
                shouldAutocorrect = true
            )
            if (AutocorrectGuards.shouldSkip(typedWord, context, pd)) {
                Timber.d("Autocorrect: skipped by safety guards (len=${typed.length})")
                val result = AutoCorrectionCandidate(typedWord, false, 0f)
                autocorrectCache[typed] = result
                return result
            }
        }

        // Get top suggestion candidates via edit distance
        val candidates = trie.findByEditDistance(typed, maxDist = autocorrectMaxEdit, maxResults = 5)
        
        if (candidates.isEmpty()) {
            Timber.d("Autocorrect: no candidates (len=${typed.length})")
            val result = AutoCorrectionCandidate(typedWord, false, 0f)
            autocorrectCache[typed] = result
            return result
        }

        val topCandidate = candidates.first()
        val suggestionFreq = topCandidate.freq
        
        // Apply confidence checks
        val checks = mutableListOf<String>()
        
        // 1. Suggestion must be different from typed
        if (topCandidate.word == typed) {
            checks.add("same word")
        }
        
        // 2. First letter must be compatible (same or adjacent QWERTY)
        if (!firstLetterCompatible(typed, topCandidate.word)) {
            checks.add("first letter incompatible")
        }
        
        // 3. Suggestion must have minimum frequency
        if (suggestionFreq < AUTOCORRECT_MIN_FREQ) {
            checks.add("freq too low ($suggestionFreq < $AUTOCORRECT_MIN_FREQ)")
        }
        
        // 4. Score ratio check: suggestion must be significantly better
        // If typed word is not in dict (freq=0), any valid suggestion passes
        // If typed word IS in dict, suggestion must score much higher
        val scoreRatioPassed = if (typedFreq == 0) {
            suggestionFreq >= AUTOCORRECT_MIN_FREQ
        } else {
            suggestionFreq.toFloat() / typedFreq.toFloat() >= autocorrectScoreRatio
        }
        
        if (!scoreRatioPassed) {
            checks.add("score ratio insufficient (${suggestionFreq}/${typedFreq} < $autocorrectScoreRatio)")
        }
        
        // Compute confidence (0.0 - 1.0)
        val confidence = if (typedFreq == 0) {
            // Typed word not in dict: confidence based on suggestion frequency
            (suggestionFreq.toFloat() / 100_000f).coerceIn(0f, 1f)
        } else {
            // Both in dict: confidence based on ratio
            (suggestionFreq.toFloat() / (typedFreq.toFloat() * autocorrectScoreRatio)).coerceIn(0f, 1f)
        }
        
        val shouldCorrect = checks.isEmpty()
        
        if (shouldCorrect) {
            Timber.d("Autocorrect: correcting (typedLen=${typed.length} → suggestionLen=${topCandidate.word.length}, confidence=${"%.2f".format(confidence)}, freq=$suggestionFreq)")
        } else {
            Timber.d("Autocorrect: NOT corrected (typedLen=${typed.length}, suggestionLen=${topCandidate.word.length}): ${checks.joinToString(", ")}")
        }
        
        val result = AutoCorrectionCandidate(
            suggestion = topCandidate.word,
            shouldAutoCorrect = shouldCorrect,
            confidence = confidence
        )
        autocorrectCache[typed] = result
        return result
    }

    private fun firstLetterCompatible(typed: String, correction: String): Boolean {
        if (typed.isEmpty() || correction.isEmpty()) return false
        val t = typed[0].lowercaseChar()
        val c = correction[0].lowercaseChar()
        if (t == c) return true
        
        // QWERTY adjacency map
        val adjacent = mapOf(
            'q' to setOf('w', 'a'),
            'w' to setOf('q', 'e', 'a', 's'),
            'e' to setOf('w', 'r', 's', 'd'),
            'r' to setOf('e', 't', 'd', 'f'),
            't' to setOf('r', 'y', 'f', 'g'),
            'y' to setOf('t', 'u', 'g', 'h'),
            'u' to setOf('y', 'i', 'h', 'j'),
            'i' to setOf('u', 'o', 'j', 'k'),
            'o' to setOf('i', 'p', 'k', 'l'),
            'p' to setOf('o', 'l', 'ñ'),
            'a' to setOf('q', 'w', 's', 'z'),
            's' to setOf('a', 'w', 'e', 'd', 'z', 'x'),
            'd' to setOf('s', 'e', 'r', 'f', 'x', 'c'),
            'f' to setOf('d', 'r', 't', 'g', 'c', 'v'),
            'g' to setOf('f', 't', 'y', 'h', 'v', 'b'),
            'h' to setOf('g', 'y', 'u', 'j', 'b', 'n'),
            'j' to setOf('h', 'u', 'i', 'k', 'n', 'm'),
            'k' to setOf('j', 'i', 'o', 'l', 'm'),
            'l' to setOf('k', 'o', 'p', 'ñ'),
            'ñ' to setOf('l', 'p'),
            'z' to setOf('a', 's', 'x'),
            'x' to setOf('z', 's', 'd', 'c'),
            'c' to setOf('x', 'd', 'f', 'v'),
            'v' to setOf('c', 'f', 'g', 'b'),
            'b' to setOf('v', 'g', 'h', 'n'),
            'n' to setOf('b', 'h', 'j', 'm'),
            'm' to setOf('n', 'j', 'k')
        )
        
        return adjacent[t]?.contains(c) == true
    }

    override fun close() {
        savePersistedData(currentLang)
        reRanker.close()
        isReady = false
    }

    fun isReady() = isReady
}
