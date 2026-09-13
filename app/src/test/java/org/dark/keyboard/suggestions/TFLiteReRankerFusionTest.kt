package org.dark.keyboard.suggestions

import org.junit.Assert.*
import org.junit.Test

/**
 * Tests de TFLiteReRanker.fuseRankings() — la función pura de Reciprocal Rank
 * Fusion que combina el ranking de Fase 1+2 (frecuencia+bigram+historial) con
 * el ranking de similitud T5.
 *
 * No requiere Robolectric ni el modelo TFLite real (34MB, no se descarga en
 * tests): fuseRankings() es una función matemática pura sobre listas/mapas.
 *
 * Contexto del bug que esto previene: antes, rerank() descartaba por completo
 * el orden de Fase 1+2 y reordenaba solo por cosine similarity de T5 — una
 * señal semántica más débil/ruidosa que freq+bigram para predecir la próxima
 * palabra. Eso podía hacer que sugerencias ya bien rankeadas terminaran
 * abajo. Ahora se fusionan ambos rankings por posición (RRF), ponderando
 * Fase 1+2 más alto.
 */
class TFLiteReRankerFusionTest {

    private fun fuse(candidates: List<String>, t5Scores: Map<String, Float>) =
        TFLiteReRanker.fuseRankings(candidates, t5Scores)

    @Test fun `sin scores T5, devuelve el orden de fase 1+2 sin cambios`() {
        val candidates = listOf("que", "quiero", "queso")
        assertEquals(candidates, fuse(candidates, emptyMap()))
    }

    @Test fun `ambos rankings de acuerdo, el orden se mantiene`() {
        val candidates = listOf("hola", "hole", "holi")
        // T5 coincide exactamente con el orden de fase 1+2
        val t5Scores = mapOf("hola" to 0.9f, "hole" to 0.5f, "holi" to 0.1f)
        assertEquals(candidates, fuse(candidates, t5Scores))
    }

    @Test fun `T5 no puede invertir un ranking fase1+2 muy superior`() {
        // "hola" es rank0 en fase1+2 (la mejor, por mucho margen sobre "chau",
        // que es la ultima, rank11); T5 invierte esa preferencia (chau mejor,
        // hola peor). Con W_PHASE12=0.65 > W_T5=0.35, y un gap de fase1+2 tan
        // grande (11 posiciones) frente a un gap de T5 de solo 1, "hola" debe
        // seguir ganando: T5 no puede voltear una diferencia estadistica grande.
        val candidates = listOf("hola") + (1..10).map { "relleno$it" } + listOf("chau")
        val t5Scores = mapOf("chau" to 1.0f, "hola" to 0.0f)
        val fused = fuse(candidates, t5Scores)
        assertEquals("hola", fused.first())
    }

    @Test fun `T5 SI puede promover un candidato cercano en fase1+2 si su preferencia es clara`() {
        // "casa" (rank0) y "cosa" (rank1) estan adyacentes en fase1+2 (gap minimo).
        // T5 invierte el orden COMPLETO de los 4: cosa mejor, casa peor.
        // El gap de T5 entre casa y cosa (3 posiciones) supera el gap de fase1+2
        // (1 posicion) lo suficiente para compensar W_PHASE12 > W_T5 y "cosa" pasa a #1.
        val candidates = listOf("casa", "cosa", "resto1", "resto2")
        val t5Scores = mapOf(
            "cosa" to 0.95f,
            "resto1" to 0.5f,
            "resto2" to 0.3f,
            "casa" to 0.0f
        )
        val fused = fuse(candidates, t5Scores)
        assertEquals("cosa", fused.first())
    }

    @Test fun `palabras sin score T5 (embedding fallo) no rompen la fusion`() {
        val candidates = listOf("uno", "dos", "tres")
        // Solo "dos" tiene score T5 (p.ej. "uno" y "tres" fallaron al embeber)
        val t5Scores = mapOf("dos" to 0.8f)
        val fused = fuse(candidates, t5Scores)
        assertEquals(3, fused.size)
        assertTrue(fused.containsAll(candidates))
    }

    @Test fun `preserva todas las palabras de entrada, sin duplicar ni perder`() {
        val candidates = listOf("a", "b", "c", "d", "e")
        val t5Scores = mapOf("e" to 0.9f, "c" to 0.5f, "a" to 0.1f)
        val fused = fuse(candidates, t5Scores)
        assertEquals(candidates.toSet(), fused.toSet())
        assertEquals(candidates.size, fused.size)
    }

    @Test fun `lista de un solo candidato se mantiene igual`() {
        val candidates = listOf("solo")
        assertEquals(candidates, fuse(candidates, mapOf("solo" to 0.5f)))
    }

    @Test fun `lista vacia no rompe`() {
        assertEquals(emptyList<String>(), fuse(emptyList(), mapOf("x" to 1.0f)))
    }
}
