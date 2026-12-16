package org.dark.keyboard.util

import android.view.inputmethod.InputConnection
import org.dark.keyboard.autocorrect.AutocorrectEngine

/**
 * Extension functions for IME InputConnection operations.
 *
 * Centralizes repetitive patterns to enforce DRY and ensure
 * consistent behavior across the keyboard.
 */

/**
 * Finish composing only if there is an active composing word.
 *
 * Avoids unnecessary IPC calls to [InputConnection.finishComposingText]
 * when there is no composing text to finish.
 *
 * Call this instead of the manual pattern:
 * ```kotlin
 * if (autocorrect.getComposing().isNotEmpty()) {
 *     autocorrect.onFinishComposing()
 *     ic.finishComposingText()
 * }
 * ```
 *
 * @param autocorrect The autocorrect engine to clear state on
 */
fun InputConnection.finishAutocorrectIfActive(autocorrect: AutocorrectEngine) {
    if (autocorrect.getComposing().isNotEmpty()) {
        autocorrect.onFinishComposing()
        finishComposingText()
    }
}

/**
 * Finish composing unconditionally.
 *
 * Use when you want to ensure composing is cleared regardless of state,
 * such as before navigation keys or commitText operations.
 */
fun InputConnection.finishAutocorrect(autocorrect: AutocorrectEngine) {
    autocorrect.onFinishComposing()
    finishComposingText()
}

/**
 * Borra la palabra en composición y termina el composing, en un batch edit.
 *
 * Para el backspace sobre la única letra en composición: finishComposingText
 * solo confirmaría la letra en el campo en vez de borrarla.
 *
 * @return el resultado de setComposingText("") (false si el editor la rechazó).
 */
fun InputConnection.deleteComposingAndFinish(autocorrect: AutocorrectEngine): Boolean {
    beginBatchEdit()
    try {
        val ok = setComposingText("", 1)
        finishAutocorrect(autocorrect)
        return ok
    } finally {
        endBatchEdit()
    }
}

/**
 * Posición absoluta del cursor según el editor, o -1 si no se puede saber.
 *
 * Solo en Android 12+ (API 31), con getSurroundingText(0, 0, 0), que informa el
 * offset absoluto del texto devuelto. Devuelve -1 si hay texto seleccionado, si
 * el editor no conoce el offset o en versiones anteriores. No usar
 * getTextBeforeCursor(n).length para esto: se recorta a n caracteres.
 */
fun InputConnection.cursorPositionOrMinusOne(): Int {
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
        val surrounding = try {
            getSurroundingText(0, 0, 0)
        } catch (e: RuntimeException) {
            null
        } ?: return -1
        val offset = surrounding.offset
        val start = surrounding.selectionStart
        if (offset < 0 || start < 0 || start != surrounding.selectionEnd) return -1
        return offset + start
    }
    return -1
}

/**
 * Posición del cursor para seguirlo tras una operación del teclado, o -1.
 *
 * 1. [cursorPositionOrMinusOne] (Android 12+, exacta).
 * 2. Si no, getTextBeforeCursor([probeChars]): si devuelve menos de lo pedido
 *    llegó al inicio del texto y su largo es la posición. Con más texto el largo
 *    solo dice que hay al menos [probeChars] caracteres, así que devuelve -1.
 */
fun InputConnection.cursorPositionOrProbe(probeChars: Int): Int {
    val real = cursorPositionOrMinusOne()
    if (real >= 0) return real
    val before = getTextBeforeCursor(probeChars, 0) ?: return -1
    return if (before.length < probeChars) before.length else -1
}
