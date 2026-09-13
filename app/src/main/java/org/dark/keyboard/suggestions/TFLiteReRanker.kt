package org.dark.keyboard.suggestions

import android.content.Context
import timber.log.Timber
import org.tensorflow.lite.Interpreter
import java.io.File
import java.io.FileInputStream
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * Re-ranker T5 — Fase 3 del pipeline de sugerencias de DarkKeyboard.
 *
 * Modelo: t5_small_multi encoder mean-pool, TFLite INT8 (34MB).
 * Tokenizador: SentencePiece puro Kotlin (spiece.model, ~800KB).
 * Aceleración: XNNPack (built-in en TFLite 2.16+, recomendado para Android 15+).
 *
 * ── Arquitectura ─────────────────────────────────────────────────────────────
 *
 *   Trie → top-20 candidatos YA ORDENADOS por Fase 1+2 [~1ms]
 *       ↓
 *   T5 embed(context)       → ctxEmb  [float[512]]
 *   T5 embed(word) (cacheado — no depende del contexto) → wordEmb [float[512]]
 *       ↓
 *   t5Score_i = cosine_similarity(ctxEmb, wordEmb)
 *       ↓
 *   fuseRankings(): Reciprocal Rank Fusion combina el rank de Fase 1+2
 *   (orden de entrada) con el rank de T5 — NO reemplaza el orden de Fase 1+2,
 *   lo afina. La cosine similarity de un encoder mean-pooled mide parecido
 *   semántico/temático, una señal más débil y ruidosa que freq+bigram+historial
 *   para predecir "qué palabra sigue"; por eso pesa menos (W_PHASE12 > W_T5)
 *   y solo puede reordenar candidatos ya razonables, no invertir el ranking
 *   estadístico entero.
 *       ↓
 *   Top-N final
 *
 * ── Modelo TFLite ────────────────────────────────────────────────────────────
 *
 *   Signature : "serving_default"
 *   Inputs    : encoder_token_ids [1,32] int32
 *               encoder_padding_mask [1,32] int32
 *   Output    : output_0 [1,512] float32
 */
class TFLiteReRanker(private val context: Context) : ReRanker {

    override val name = "T5 Encoder Re-ranker (t5_small_multi)"
    override var isAvailable = false
        private set

    companion object {
        private const val MODEL_FILE    = "suggestions_model.tflite"
        private const val SIGNATURE_KEY = "serving_default"
        private const val SEQ_LEN       = 32
        private const val HIDDEN_SIZE   = 512
        private const val IN_TOKEN_IDS  = "encoder_token_ids"
        private const val IN_MASK       = "encoder_padding_mask"
        private const val OUT_EMBEDDING = "output_0"

        // Cache LRU de embeddings por palabra — el embedding de una palabra NO
        // depende del contexto, y las mismas ~50 palabras funcionales (que, el,
        // la, de, en...) aparecen como candidatas en casi cada sugerencia.
        private const val EMBEDDING_CACHE_SIZE = 300

        // RRF (Reciprocal Rank Fusion, Cormack et al. 2009) — k=60 es el valor
        // estándar de la literatura, evita sobre-ponderar el rank #1 vs #2.
        private const val RRF_K = 60.0

        // Fase 1+2 (frecuencia+bigram+historial del usuario) es la señal
        // principal, ya afinada y confiable. T5 aporta contexto semántico pero
        // es más ruidoso — pesa menos para que solo afine el orden entre
        // candidatos ya razonables, sin poder invertirlo por completo.
        private const val W_PHASE12 = 0.65
        private const val W_T5      = 0.35

        /**
         * Combina el ranking de Fase 1+2 (orden de entrada de [candidates], el
         * mejor primero) con las cosine similarities de T5 vía Reciprocal Rank
         * Fusion, en vez de un promedio de scores crudos.
         *
         * Por qué RRF y no promediar magnitudes directamente: el score de
         * Fase 1+2 (suma de corpus+user+bigram, sin cota superior) y la cosine
         * similarity de T5 (-1..1) viven en escalas incomparables — promediarlas
         * requeriría calibrar pesos por escala, frágil y dependiente de los
         * datos. RRF fusiona por POSICIÓN en cada ranking, no por magnitud,
         * evitando ese problema.
         *
         * Función pura (sin dependencia de Android/TFLite) para poder testearla
         * sin Robolectric ni el modelo real de 34MB.
         */
        internal fun fuseRankings(
            candidates: List<String>,
            t5Scores: Map<String, Float>
        ): List<String> {
            if (t5Scores.isEmpty()) return candidates

            val t5RankByWord = t5Scores.entries
                .sortedByDescending { it.value }
                .mapIndexed { rank, entry -> entry.key to rank }
                .toMap()

            return candidates.mapIndexed { phase12Rank, word ->
                val phase12Rrf = 1.0 / (RRF_K + phase12Rank)
                val t5Rank = t5RankByWord[word]
                val t5Rrf = if (t5Rank != null) 1.0 / (RRF_K + t5Rank) else 0.0
                word to (W_PHASE12 * phase12Rrf + W_T5 * t5Rrf)
            }.sortedByDescending { it.second }.map { it.first }
        }
    }

    private var interpreter : Interpreter? = null
    private var tokenizer   : SentencePieceTokenizer? = null
    private val lock = Any()

    // word (tal cual aparece en candidates) → embedding. Ver EMBEDDING_CACHE_SIZE.
    private val embeddingCache = object : LinkedHashMap<String, FloatArray>(
        EMBEDDING_CACHE_SIZE, 0.75f, true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>?): Boolean {
            return size > EMBEDDING_CACHE_SIZE
        }
    }

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    override fun initialize() {
        val modelFile = ModelDownloader.modelFile(context)
        if (!modelFile.exists()) {
            Timber.i("T5 model not found — download via Settings")
            return
        }

        // Seguridad: nunca cargar un .tflite sin verificar su integridad primero,
        // sin importar cómo llegó a disco (descarga fresca ya verificada por
        // ModelDownloader, descarga de una versión anterior a este check, archivo
        // corrupto por I/O, o manipulado). Un flatbuffer corrupto cargado en el
        // Interpreter nativo puede crashear el proceso; uno manipulado podría ser
        // un vector de ataque. Se borra y se aborta la inicialización en vez de
        // arriesgarse a cargarlo.
        if (!ModelDownloader.verifyChecksum(context)) {
            Timber.e("T5 model checksum mismatch — deleting, AI re-ranking disabled until re-download")
            modelFile.delete()
            return
        }

        try {
            tokenizer = SentencePieceTokenizer(context).also { it.load() }
            if (tokenizer?.isReady != true) {
                Timber.w("SentencePiece not ready: ${tokenizer?.debugInfo()}")
                return
            }

            initInterpreter(modelFile)
            isAvailable = true

            Timber.i(
                "T5 ReRanker ready | ${modelFile.length() / 1_048_576}MB " +
                "| ${tokenizer?.debugInfo()} | XNNPack | seq=$SEQ_LEN"
            )
        } catch (e: Exception) {
            Timber.e(e, "T5 ReRanker init failed")
            close()
        }
    }

    private fun initInterpreter(modelFile: File) {
        val modelBuffer: MappedByteBuffer = FileInputStream(modelFile).channel.use { ch ->
            ch.map(FileChannel.MapMode.READ_ONLY, 0, modelFile.length())
        }

        val options = Interpreter.Options().apply {
            setNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
            // XNNPack está habilitado por defecto en TFLite 2.16+
            // NNAPI está deprecated desde Android 14 — no necesitamos añadir delegates
        }

        interpreter = Interpreter(modelBuffer, options)

        val interp = interpreter!!
        Timber.i("Interpreter: inputs=${interp.inputTensorCount}, outputs=${interp.outputTensorCount}, delegate=XNNPack")
        repeat(interp.inputTensorCount) { i ->
            val t = interp.getInputTensor(i)
            Timber.d("Input[$i] '${t.name()}' shape=${t.shape().toList()} dtype=${t.dataType()}")
        }
    }

    // ── Re-ranking ────────────────────────────────────────────────────────────

    override fun rerank(candidates: List<String>, context: String): List<String> {
        if (!isAvailable || interpreter == null || candidates.size <= 1) return candidates

        return try {
            val ctxEmb = embed(context) ?: return candidates

            // Embeddings de palabra cacheados (no dependen del contexto) —
            // ctxEmb SÍ cambia en cada tecla, no se cachea.
            val t5Scores = candidates.mapNotNull { word ->
                val wordEmb = getOrComputeEmbedding(word) ?: return@mapNotNull null
                val score = cosineSimilarity(ctxEmb, wordEmb)
                Timber.v("T5 '$word' score=${"%.4f".format(score)}")
                word to score
            }.toMap()

            if (t5Scores.isEmpty()) candidates else fuseRankings(candidates, t5Scores)

        } catch (e: Exception) {
            Timber.e(e, "Rerank failed")
            candidates
        }
    }

    private fun getOrComputeEmbedding(word: String): FloatArray? {
        embeddingCache[word]?.let { return it }
        val emb = embed(word) ?: return null
        embeddingCache[word] = emb
        return emb
    }

    // ── Inferencia ────────────────────────────────────────────────────────────

    fun embed(text: String): FloatArray? {
        val tok = tokenizer ?: return null
        val tokenIds    = tok.encodeToArray(text, SEQ_LEN)
        val paddingMask = tok.paddingMask(tokenIds)
        return runInference(tokenIds, paddingMask)
    }

    private fun runInference(tokenIds: IntArray, paddingMask: IntArray): FloatArray? {
        val interp = interpreter ?: return null
        return synchronized(lock) {
            try {
                val inputMap: Map<String, Any> = mapOf(
                    IN_TOKEN_IDS to Array(1) { tokenIds },
                    IN_MASK      to Array(1) { paddingMask }
                )
                val outputBuf = Array(1) { FloatArray(HIDDEN_SIZE) }
                val outputMap: MutableMap<String, Any> = mutableMapOf(OUT_EMBEDDING to outputBuf)

                try {
                    interp.runSignature(inputMap, outputMap, SIGNATURE_KEY)
                } catch (_: Exception) {
                    interp.runForMultipleInputsOutputs(
                        arrayOf(Array(1) { tokenIds }, Array(1) { paddingMask }),
                        mapOf(0 to outputBuf)
                    )
                }

                outputBuf[0]
            } catch (e: Exception) {
                Timber.e(e, "T5 inference error")
                null
            }
        }
    }

    // ── Utilidades ────────────────────────────────────────────────────────────

    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        var dot = 0.0; var na = 0.0; var nb = 0.0
        for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        val denom = Math.sqrt(na * nb)
        return if (denom > 1e-9) (dot / denom).toFloat() else 0f
    }

    override fun close() {
        try { interpreter?.close() } catch (_: Exception) {}
        interpreter = null
        tokenizer   = null
        embeddingCache.clear()
        isAvailable = false
        Timber.d("T5 ReRanker closed")
    }
}
