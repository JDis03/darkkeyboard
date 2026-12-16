package org.dark.keyboard.autocorrect

/**
 * Ventana de "deshacer" de la última autocorrección aplicada al pulsar espacio.
 *
 * Se abre cuando se reemplaza la palabra escrita por la corrección y se cierra en
 * cuanto el usuario hace otra cosa: escribir, puntuación, flechas, tocar una
 * sugerencia, pegar, cambiar de campo, seleccionar o mover el cursor. Mientras
 * está abierta, el primer backspace restaura lo que el usuario escribió.
 *
 * Esta clase solo lleva el estado y no toca el InputConnection. Antes de
 * reemplazar nada, [AutocorrectCommitter.undo] comprueba además que el texto
 * antes del cursor sigue siendo exactamente lo que insertó la corrección.
 *
 * Sobre la posición del cursor: onUpdateSelection llega de forma asíncrona, así
 * que justo después de corregir pueden llegar todavía avisos atrasados de las
 * letras anteriores. Los avisos sí llegan en orden: la app los envía con
 * IInputMethodSession.updateSelection, una interfaz binder oneway, y esas llamadas
 * al mismo objeto se entregan en el orden en que se hicieron (IBinder.FLAG_ONEWAY).
 * Por eso se distingue:
 * - Antes del eco de la corrección (cursor en [Record.anchor]): un aviso con región
 *   de composición (candidatesEnd >= 0) es atrasado, porque la corrección termina
 *   el composing, y se ignora. Uno sin composing que avanza hacia el ancla también
 *   es atrasado y se ignora. Cualquier otro cierra.
 * - Después del eco ya no puede llegar ningún aviso atrasado: cualquier aviso fuera
 *   del ancla, o con composing (que solo lo crea otro, porque una letra cierra la
 *   ventana), cierra.
 * Ante la duda se cierra: perder el deshacer es inocuo, reemplazar texto ajeno no.
 */
class AutocorrectUndoWindow {

    data class Record(
        /** Lo que escribió el usuario, p. ej. "salte". */
        val original: String,
        /** La corrección insertada, sin el espacio, p. ej. "sale". */
        val corrected: String,
        /** Posición absoluta del cursor justo después de [inserted], o -1 si no se conoce. */
        val anchor: Int,
        /** true cuando el editor ya informó el cursor en [anchor]. */
        val confirmed: Boolean = false,
    ) {
        /** Texto que la corrección dejó antes del cursor: la palabra corregida y el espacio. */
        val inserted: String get() = "$corrected "
    }

    var record: Record? = null
        private set

    val isOpen: Boolean get() = record != null

    fun open(original: String, corrected: String, anchor: Int) {
        record = Record(original, corrected, if (anchor >= 0) anchor else -1)
    }

    fun close() {
        record = null
    }

    /** Llamar con cada onUpdateSelection, antes de cualquier otro filtro. */
    fun onSelectionUpdate(oldSelStart: Int, newSelStart: Int, newSelEnd: Int, candidatesEnd: Int) {
        val r = record ?: return
        if (candidatesEnd >= 0) {
            if (r.confirmed) close()
            return
        }
        if (newSelStart != newSelEnd) {
            // Con texto seleccionado, backspace debe borrar la selección.
            close()
            return
        }
        when {
            // Sin ancla conocida, el primer aviso con cursor simple es el eco de la corrección.
            r.anchor < 0 -> record = r.copy(anchor = newSelStart, confirmed = true)
            newSelStart == r.anchor -> if (!r.confirmed) record = r.copy(confirmed = true)
            r.confirmed -> close()
            isTowardAnchor(oldSelStart, newSelStart, r.anchor) -> Unit
            else -> close()
        }
    }

    /**
     * Para el backspace actual: devuelve el registro si se puede deshacer y cierra
     * la ventana en cualquier caso (solo el primer backspace deshace).
     *
     * @param hasSelection si hay texto seleccionado.
     * @param cursorNow posición absoluta real del cursor, o -1 si no se conoce.
     */
    fun consumeForBackspace(hasSelection: Boolean, cursorNow: Int): Record? {
        val r = record ?: return null
        record = null
        if (hasSelection) return null
        if (r.anchor >= 0 && cursorNow >= 0 && cursorNow != r.anchor) return null
        return r
    }

    private fun isTowardAnchor(old: Int, new: Int, anchor: Int): Boolean {
        if (old < 0) return false
        return (new - old).toLong() * (anchor - new).toLong() >= 0L
    }
}
