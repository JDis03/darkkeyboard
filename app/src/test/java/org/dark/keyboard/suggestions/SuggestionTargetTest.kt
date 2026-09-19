package org.dark.keyboard.suggestions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests de SuggestionTarget — la lógica pura de a qué texto aplica una
 * sugerencia cuando el usuario la toca.
 *
 * Bug que previenen (reportado por el usuario): "la sugerencia aparece, no la
 * selecciono, y cuando la selecciono se pone aparte de lo ya escrito".
 *
 * Eran tres defectos con el mismo síntoma:
 *  A) la barra no se limpiaba cuando el motor devolvía 0 resultados, así que
 *     seguía mostrando las sugerencias del estado anterior;
 *  B) la detección de palabra parcial solo miraba el espacio literal, así que
 *     con un salto de línea antes del cursor borraba de más;
 *  C) ventana de carrera: entre que cambia el texto y llega el resultado async,
 *     la barra muestra sugerencias del estado viejo.
 *
 * Acá se cubre la lógica pura de B y C. No requiere Robolectric.
 */
class SuggestionTargetTest {

    // ── partialWordBefore ────────────────────────────────────────────────

    @Test
    fun `palabra en curso es la corrida no-blanca antes del cursor`() {
        assertEquals("hol", SuggestionTarget.partialWordBefore("hol"))
        assertEquals("mundo", SuggestionTarget.partialWordBefore("hola mundo"))
    }

    @Test
    fun `texto terminado en espacio no tiene palabra en curso`() {
        assertEquals("", SuggestionTarget.partialWordBefore("hol "))
        assertEquals("", SuggestionTarget.partialWordBefore("hola mundo "))
    }

    @Test
    fun `texto vacio no tiene palabra en curso`() {
        assertEquals("", SuggestionTarget.partialWordBefore(""))
    }

    /**
     * Regresión del bug B. Con la lógica vieja (`!endsWith(" ")` +
     * `trimEnd().split(...)`), "hola\n" daba partial="hola", y como ese valor
     * se usa como cantidad de caracteres a borrar antes del cursor,
     * deleteSurroundingText(4) se comía "ola\n" — dejaba "h" y el resultado de
     * tocar la sugerencia "hola" era "hhola". Ahora el salto de línea cuenta
     * como fin de palabra, igual que el espacio.
     */
    @Test
    fun `salto de linea cuenta como fin de palabra y no arrastra la linea anterior`() {
        assertEquals("", SuggestionTarget.partialWordBefore("hola\n"))
        assertEquals("", SuggestionTarget.partialWordBefore("primera linea\n"))
    }

    @Test
    fun `tab cuenta como fin de palabra`() {
        assertEquals("", SuggestionTarget.partialWordBefore("hola\t"))
    }

    @Test
    fun `palabra al inicio de una linea nueva se detecta sin arrastrar la anterior`() {
        assertEquals("mun", SuggestionTarget.partialWordBefore("hola\nmun"))
    }

    /**
     * La longitud del prefijo es exactamente cuántos chars hay que borrar.
     * Si esto se desalinea, se borra de más (come texto previo) o de menos
     * (deja restos pegados) — las dos formas del síntoma reportado.
     */
    @Test
    fun `longitud del prefijo coincide con los chars a borrar antes del cursor`() {
        val texto = "escribiendo algo mund"
        val partial = SuggestionTarget.partialWordBefore(texto)
        assertEquals("mund", partial)
        assertEquals("escribiendo algo ", texto.dropLast(partial.length))
    }

    @Test
    fun `puntuacion pegada a la palabra se mantiene en el prefijo como antes`() {
        // Comportamiento preexistente, verificado para no introducir regresión:
        // split(\s+) tampoco separaba la puntuación pegada.
        assertEquals("(hola", SuggestionTarget.partialWordBefore("texto (hola"))
    }

    // ── isStale ──────────────────────────────────────────────────────────

    @Test
    fun `sin sugerencias visibles nada esta obsoleto`() {
        assertFalse(SuggestionTarget.isStale(null, ""))
        assertFalse(SuggestionTarget.isStale(null, "hol"))
    }

    @Test
    fun `completado aplicado sobre la misma palabra en curso no esta obsoleto`() {
        assertFalse(SuggestionTarget.isStale(computedForCompletion = true, currentPartial = "hol"))
    }

    @Test
    fun `proxima palabra aplicada en slot de proxima palabra no esta obsoleto`() {
        assertFalse(SuggestionTarget.isStale(computedForCompletion = false, currentPartial = ""))
    }

    /**
     * Regresión del bug A+C, el caso exacto reportado: la sugerencia se calculó
     * completando "hol", el usuario NO la tocó, apretó espacio (ahora el slot es
     * de próxima palabra), y recién ahí la tocó. Aplicarla ahí la insertaría
     * aparte: "hol" + "hola" → "hol hola".
     */
    @Test
    fun `completado tocado despues de que el slot paso a proxima palabra esta obsoleto`() {
        assertTrue(SuggestionTarget.isStale(computedForCompletion = true, currentPartial = ""))
    }

    /**
     * El caso inverso NO es obsoleto: el guard es deliberadamente asimétrico.
     * Una predicción de próxima palabra tocada cuando el usuario ya empezó a
     * teclear simplemente reemplaza la palabra en curso ("hola " + "mun" +
     * tocar "mundo" → "hola mundo"), que es justo lo que el usuario pidió.
     * Descartarla solo produciría un tap muerto, sin evitar ningún daño.
     */
    @Test
    fun `proxima palabra tocada despues de empezar a teclear NO esta obsoleto`() {
        assertFalse(SuggestionTarget.isStale(computedForCompletion = false, currentPartial = "mun"))
    }

    /**
     * El criterio es por TIPO de slot, no igualdad estricta del prefijo: seguir
     * tecleando dentro de la misma palabra NO debe invalidar el tap, o los taps
     * se sentirían muertos mientras uno escribe.
     */
    @Test
    fun `seguir tecleando la misma palabra no invalida el tap`() {
        assertFalse(SuggestionTarget.isStale(computedForCompletion = true, currentPartial = "hola"))
    }
}
