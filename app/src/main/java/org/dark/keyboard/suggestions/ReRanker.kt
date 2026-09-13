package org.dark.keyboard.suggestions

/**
 * Interfaz de re-ranking para la Fase 3.
 *
 * El re-ranker toma candidatos del trie (ya con Frequency Overlay) y AFINA
 * ese orden usando contexto semántico profundo (T5 encoder) — implementaciones
 * correctas deben combinar (blend) su señal con el orden de entrada, no
 * reemplazarlo por completo: freq+bigram+historial ya es una señal confiable,
 * el reranker neural es más ruidoso y solo debería desempatar/afinar.
 *
 * Patrón GBoard/SwiftKey:
 *   Trie → top-20 candidatos → ReRanker → top-3 final
 *
 * Implementaciones:
 *   NoOpReRanker   — Fase 1+2, no hace nada (0 overhead)
 *   TFLiteReRanker — Fase 3, usa T5 encoder + Reciprocal Rank Fusion
 */
interface ReRanker {

    /**
     * Re-rankea una lista de candidatos dado el contexto.
     *
     * @param candidates Lista de palabras candidatas, YA ordenadas por Fase 1+2
     *                   (la primera es la de mayor score fase1+2)
     * @param context    Texto antes del cursor (para contexto)
     * @return Lista re-ordenada — el primero es el más probable
     */
    fun rerank(candidates: List<String>, context: String): List<String>

    /**
     * Inicializa el re-ranker (carga modelo, etc.)
     */
    fun initialize() {}

    /**
     * Libera recursos.
     */
    fun close() {}

    val name: String
    val isAvailable: Boolean
}

/**
 * No-op: devuelve los candidatos sin modificar.
 * Activo cuando TFLite no está disponible (APK liviano).
 */
class NoOpReRanker : ReRanker {
    override val name = "NoOp (Phase 1+2 only)"
    override val isAvailable = true
    override fun rerank(candidates: List<String>, context: String) = candidates
}
