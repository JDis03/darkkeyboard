package org.dark.keyboard.autocorrect

import android.view.inputmethod.InputConnection
import org.dark.keyboard.util.reportsSelection

/**
 * Aplica y deshace la autocorrección del espacio sobre el InputConnection.
 *
 * Usa solo operaciones relativas al cursor (deleteSurroundingText + commitText)
 * dentro de un batch edit, así que no depende de conocer la posición absoluta del
 * cursor. La versión anterior calculaba esa posición con el largo de
 * getTextBeforeCursor(1000), que se recorta a 1000 caracteres: en textos largos
 * replaceText (Android 14+) reemplazaba otro tramo del texto.
 *
 * Antes de borrar nada comprueba que el texto antes del cursor es exactamente el
 * esperado y que no hay texto seleccionado. Si no, no toca el texto y devuelve false.
 *
 * Las lecturas dentro del batch edit ven las escrituras anteriores: la documentación
 * de InputConnection exige al editor que getTextBeforeCursor sea "consistente con el
 * resultado de las últimas ediciones", y en Android las llamadas del teclado viajan
 * como binder oneway al mismo objeto, que se entregan en orden (IBinder.FLAG_ONEWAY).
 * Aun así el código solo lee antes de escribir, salvo finishComposingText, que no
 * cambia el texto.
 */
object AutocorrectCommitter {

    /**
     * Reemplaza la palabra en composición [composing] por [corrected] + espacio.
     *
     * Siempre finaliza el composing. Si devuelve false no insertó nada: el llamador
     * debe insertar el espacio normal.
     */
    fun applyCorrection(ic: InputConnection, composing: String, corrected: String): Boolean {
        if (composing.isEmpty() || corrected.isEmpty()) return false
        ic.beginBatchEdit()
        try {
            ic.finishComposingText()
            // Con texto seleccionado, deleteSurroundingText borraría antes de la
            // selección y commitText reemplazaría la selección.
            if (ic.reportsSelection()) return false
            val before = ic.getTextBeforeCursor(composing.length, 0)?.toString()
            if (before != composing) return false
            if (!ic.deleteSurroundingText(composing.length, 0)) return false
            ic.commitText("$corrected ", 1)
            return true
        } finally {
            ic.endBatchEdit()
        }
    }

    /**
     * Restaura lo que escribió el usuario en lugar de la corrección.
     *
     * Solo actúa si el texto justo antes del cursor sigue siendo la corrección con
     * su espacio. Si devuelve false no tocó el texto.
     */
    fun undo(ic: InputConnection, record: AutocorrectUndoWindow.Record): Boolean {
        val inserted = record.inserted
        ic.beginBatchEdit()
        try {
            // BaseInputConnection.deleteSurroundingText borra antes del inicio de la
            // región de composición si existe, no antes del cursor. Terminarla
            // (no cambia el texto) hace que lo leído y lo borrado sean lo mismo.
            ic.finishComposingText()
            if (ic.reportsSelection()) return false
            val before = ic.getTextBeforeCursor(inserted.length, 0)?.toString()
            if (before != inserted) return false
            if (!ic.deleteSurroundingText(inserted.length, 0)) return false
            ic.commitText(record.original, 1)
            return true
        } finally {
            ic.endBatchEdit()
        }
    }
}
