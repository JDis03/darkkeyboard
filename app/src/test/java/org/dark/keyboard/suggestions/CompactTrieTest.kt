package org.dark.keyboard.suggestions

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Regression tests for CompactTrie.findByEditDistance().
 *
 * Bug fixed: the previous implementation iterated the alphabetically-sorted
 * `words` array with a hard cap of the first 2000 entries evaluated
 * ("maxEvaluations = 2000"), regardless of first-letter compatibility.
 * Since ~8000-word dictionaries are sorted a→z, this silently made ~75% of
 * the dictionary (everything alphabetically after ~'d') unreachable for any
 * typo correction — e.g. a typo of "gracias", "porque", "quiero", "siempre"
 * (all g/p/q/s-initial) could NEVER be found, no matter maxDist.
 *
 * These tests pin real dict_es.txt words whose first letter falls in the
 * previously-unreachable range (e-z) to prevent this regressing silently.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class CompactTrieTest {

    private lateinit var trie: CompactTrie

    @Before
    fun setup() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        trie = CompactTrie(ctx, "dict_es.txt")
        trie.load()
    }

    // ── Regression: words starting after 'd' (previously unreachable) ──────

    @Test fun `typo de palabra con g encuentra gracias`() {
        // "grasias" (typo fonetico comun, falta la 'c') -> "gracias"
        val results = trie.findByEditDistance("grasias", maxDist = 2)
        assertTrue(
            "esperaba 'gracias' entre los candidatos, encontro: ${results.map { it.word }}",
            results.any { it.word == "gracias" }
        )
    }

    @Test fun `typo de palabra con p encuentra problema`() {
        // "poblema" (falta la 'r') -> "problema"
        val results = trie.findByEditDistance("poblema", maxDist = 1)
        assertTrue(
            "esperaba 'problema' entre los candidatos, encontro: ${results.map { it.word }}",
            results.any { it.word == "problema" }
        )
    }

    @Test fun `typo de palabra con q encuentra quiero`() {
        // "qiero" (falta la 'u') -> "quiero"
        val results = trie.findByEditDistance("qiero", maxDist = 1)
        assertTrue(
            "esperaba 'quiero' entre los candidatos, encontro: ${results.map { it.word }}",
            results.any { it.word == "quiero" }
        )
    }

    @Test fun `transposicion en palabra con s encuentra siempre`() {
        // "seimpre" (transposicion e-i) -> "siempre" (Damerau-Levenshtein dist=1)
        val results = trie.findByEditDistance("seimpre", maxDist = 1)
        assertTrue(
            "esperaba 'siempre' entre los candidatos, encontro: ${results.map { it.word }}",
            results.any { it.word == "siempre" }
        )
    }

    @Test fun `typo de palabra con t encuentra trabajo`() {
        // "trabjo" (falta la 'a') -> "trabajo"
        val results = trie.findByEditDistance("trabjo", maxDist = 1)
        assertTrue(
            "esperaba 'trabajo' entre los candidatos, encontro: ${results.map { it.word }}",
            results.any { it.word == "trabajo" }
        )
    }

    // ── Regression safety: words starting a-d must keep working ─────────────

    @Test fun `typo de palabra con a sigue funcionando`() {
        val freqAyuda = trie.getFreq("ayuda")
        assertTrue("'ayuda' debe existir en el dict para este test", freqAyuda > 0)
        // "ayud" -> completions/edit distance hacia "ayuda" (falta la 'a' final)
        val results = trie.findByEditDistance("ayudx", maxDist = 1)
        assertTrue(
            "esperaba 'ayuda' entre los candidatos, encontro: ${results.map { it.word }}",
            results.any { it.word == "ayuda" }
        )
    }

    // ── Ranking / API contract ───────────────────────────────────────────────

    @Test fun `resultados ordenados por frecuencia descendente`() {
        val results = trie.findByEditDistance("grasias", maxDist = 2)
        val freqs = results.map { it.freq }
        assertEquals(freqs.sortedDescending(), freqs)
    }

    @Test fun `no incluye la palabra exacta como resultado`() {
        val results = trie.findByEditDistance("gracias", maxDist = 2)
        assertFalse(results.any { it.word == "gracias" })
    }

    @Test fun `palabras muy cortas no se procesan`() {
        assertTrue(trie.findByEditDistance("ab", maxDist = 2).isEmpty())
    }

    @Test fun `respeta maxResults`() {
        val results = trie.findByEditDistance("grasias", maxDist = 2, maxResults = 3)
        assertTrue(results.size <= 3)
    }
}
