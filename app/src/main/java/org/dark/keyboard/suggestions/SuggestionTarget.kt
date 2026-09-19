package org.dark.keyboard.suggestions

/**
 * Lógica pura de "¿sobre qué texto aplica una sugerencia?".
 *
 * Extraída a funciones puras porque el bug que corrige nace justamente de
 * tener esta lógica duplicada (con criterios distintos) entre el motor que
 * CALCULA las sugerencias y el IME que las APLICA al tocarlas. Cuando ambos
 * lados no coinciden, la sugerencia se termina insertando aparte de lo ya
 * escrito, o peor, borrando de más.
 */
internal object SuggestionTarget {

    /**
     * La "palabra parcial" en curso: la corrida de caracteres no-blancos
     * inmediatamente antes del cursor.
     *
     * Devuelve "" si el texto termina en CUALQUIER blanco (espacio, salto de
     * línea, tab), lo que significa "no hay palabra en curso, estamos por
     * empezar una nueva" → la sugerencia es predicción de próxima palabra.
     *
     * Su longitud es exactamente cuántos caracteres hay que borrar antes del
     * cursor para reemplazar la palabra en curso.
     *
     * La implementación previa preguntaba solo por `endsWith(" ")` y después
     * hacía `trimEnd().split(...)`: con un texto terminado en "\n" eso daba
     * por "palabra en curso" la palabra de la línea ANTERIOR, y borrar
     * `palabra.length` caracteres se comía el salto de línea más parte de esa
     * palabra ("hola\n" + tocar "hola" → "hhola").
     */
    fun partialWordBefore(textBeforeCursor: String): String =
        textBeforeCursor.takeLastWhile { !it.isWhitespace() }

    /**
     * ¿La sugerencia visible quedó obsoleta respecto del estado actual?
     *
     * Sirve para la ventana de carrera: las sugerencias se calculan async
     * (debounce + inferencia), así que entre que cambia el texto y llega el
     * resultado nuevo, la barra sigue mostrando el resultado del estado viejo.
     *
     * El criterio NO es igualdad estricta del prefijo — eso haría que tocar
     * una sugerencia mientras se sigue tecleando no hiciera nada, y se
     * sentiría como taps muertos.
     *
     * Y es deliberadamente ASIMÉTRICO, porque las dos direcciones no son
     * igual de peligrosas:
     *
     *  - completado de palabra aplicado donde ahora NO hay palabra en curso:
     *    no hay nada que reemplazar, así que se inserta aparte de lo escrito
     *    y queda duplicado ("hol" + tocar "hola" → "hol hola"). Destructivo,
     *    hay que descartarlo.
     *
     *  - predicción de próxima palabra aplicada donde el usuario ya empezó a
     *    teclear: reemplaza la palabra en curso por la predicción, que sigue
     *    siendo válida para el mismo contexto previo. Es exactamente lo que el
     *    usuario pidió al tocarla. Descartarlo solo daría un tap muerto.
     *
     * @param computedForCompletion true si las sugerencias visibles se
     *        calcularon completando una palabra en curso, false si eran
     *        predicción de próxima palabra, null si no hay sugerencias.
     */
    fun isStale(computedForCompletion: Boolean?, currentPartial: String): Boolean {
        if (computedForCompletion != true) return false
        return currentPartial.isEmpty()
    }
}
