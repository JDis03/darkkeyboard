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
 * Backspace sobre la única letra en composición: la borra en vez de confirmarla.
 *
 * No da por hecho que el editor conserva la región de composición. Sin ella,
 * setComposingText("") no borra nada: BaseInputConnection.replaceText reemplaza
 * entonces la selección vacía. Por eso primero termina el composing y después
 * borra [letter] con deleteSurroundingText, solo si es exactamente lo que hay
 * antes del cursor y no hay texto seleccionado.
 *
 * Siempre termina el composing (también en el motor). Si devuelve false no borró
 * nada y el llamador debe hacer un backspace normal.
 */
fun InputConnection.deleteComposingLetter(autocorrect: AutocorrectEngine, letter: String): Boolean {
    beginBatchEdit()
    try {
        finishAutocorrect(autocorrect)
        if (letter.isEmpty() || reportsSelection()) return false
        if (getTextBeforeCursor(letter.length, 0)?.toString() != letter) return false
        return deleteSurroundingText(letter.length, 0)
    } finally {
        endBatchEdit()
    }
}

/**
 * true si el editor informa texto seleccionado.
 *
 * Android 12+: getSurroundingText. Si no responde, getSelectedText, que devuelve
 * null tanto sin selección como cuando el editor no contesta a tiempo
 * (RemoteInputConnection espera 2 s y devuelve null). Por eso un false no prueba
 * que no haya selección: los llamadores comprueban además el texto antes del
 * cursor, y la ventana de deshacer se cierra con cualquier aviso de selección.
 */
fun InputConnection.reportsSelection(): Boolean {
    if (cursorFromSurroundingText() == CursorInfo.Selection) return true
    return !getSelectedText(0).isNullOrEmpty()
}

/**
 * Posición absoluta del cursor según el editor, o -1 si no se puede saber.
 *
 * Solo en Android 12+ (API 31), con getSurroundingText(0, 0, 0), que informa el
 * offset absoluto del texto devuelto. Devuelve -1 si hay texto seleccionado, si
 * el editor no conoce el offset (la implementación por defecto de la interfaz
 * devuelve -1) o en versiones anteriores.
 *
 * No hay alternativa fiable antes de Android 12: getTextBeforeCursor(n) se
 * recorta a n caracteres y, según su documentación, el editor puede devolver
 * menos de n "si el rendimiento lo exige", así que su largo no es la posición.
 */
fun InputConnection.cursorPositionOrMinusOne(): Int = when (val c = cursorFromSurroundingText()) {
    is CursorInfo.At -> c.position
    else -> -1
}

private sealed class CursorInfo {
    data class At(val position: Int) : CursorInfo()
    object Selection : CursorInfo()
    object Unknown : CursorInfo()
}

private fun InputConnection.cursorFromSurroundingText(): CursorInfo {
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
        val surrounding = try {
            getSurroundingText(0, 0, 0)
        } catch (e: RuntimeException) {
            null
        } ?: return CursorInfo.Unknown
        val start = surrounding.selectionStart
        val end = surrounding.selectionEnd
        if (start < 0 || end < 0) return CursorInfo.Unknown
        // SurroundingText admite la selección invertida (start > end).
        if (start != end) return CursorInfo.Selection
        val offset = surrounding.offset
        if (offset < 0) return CursorInfo.Unknown
        return CursorInfo.At(offset + start)
    }
    return CursorInfo.Unknown
}
