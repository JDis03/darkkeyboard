package org.dark.keyboard.autocorrect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests de la ventana de deshacer. Escenario base: "hola salte" corregido a
 * "hola sale " → el cursor queda en 10 (el ancla).
 */
class AutocorrectUndoWindowTest {

    private val noComposing = -1

    private fun openWindow(anchor: Int = 10) = AutocorrectUndoWindow().apply {
        open(original = "salte", corrected = "sale", anchor = anchor)
    }

    @Test
    fun `inserted is the correction plus the space`() {
        val w = openWindow()
        assertEquals("sale ", w.record!!.inserted)
    }

    @Test
    fun `backspace right after the correction gets the record`() {
        val w = openWindow()
        val r = w.consumeForBackspace(hasSelection = false, cursorNow = 10)
        assertNotNull(r)
        assertEquals("salte", r!!.original)
        assertFalse(w.isOpen)
    }

    @Test
    fun `only the first backspace undoes`() {
        val w = openWindow()
        w.consumeForBackspace(hasSelection = false, cursorNow = 10)
        assertNull(w.consumeForBackspace(hasSelection = false, cursorNow = 10))
    }

    @Test
    fun `echo of the correction confirms and keeps the window open`() {
        val w = openWindow()
        w.onSelectionUpdate(oldSelStart = 10, newSelStart = 10, newSelEnd = 10, candidatesEnd = noComposing)
        assertTrue(w.isOpen)
        assertTrue(w.record!!.confirmed)
    }

    @Test
    fun `cursor move after the echo closes the window`() {
        val w = openWindow()
        w.onSelectionUpdate(10, 10, 10, noComposing)
        w.onSelectionUpdate(10, 3, 3, noComposing)
        assertFalse(w.isOpen)
    }

    @Test
    fun `cursor move back before the echo closes the window`() {
        val w = openWindow()
        w.onSelectionUpdate(oldSelStart = 10, newSelStart = 2, newSelEnd = 2, candidatesEnd = noComposing)
        assertFalse(w.isOpen)
    }

    @Test
    fun `cursor move past the anchor before the echo closes the window`() {
        val w = openWindow()
        w.onSelectionUpdate(oldSelStart = 10, newSelStart = 14, newSelEnd = 14, candidatesEnd = noComposing)
        assertFalse(w.isOpen)
    }

    @Test
    fun `belated update moving toward the anchor is ignored`() {
        // Aviso atrasado del espacio anterior a la palabra: 4 → 5, ancla 10.
        val w = openWindow()
        w.onSelectionUpdate(oldSelStart = 4, newSelStart = 5, newSelEnd = 5, candidatesEnd = noComposing)
        assertTrue(w.isOpen)
        assertFalse(w.record!!.confirmed)
    }

    @Test
    fun `belated letter updates with composing are ignored even past the anchor`() {
        // "hola saltee" (cursor 11) corregido a "hola sale " (ancla 10): el aviso
        // atrasado de la última letra llega con composing y no debe cerrar ni confirmar.
        val w = AutocorrectUndoWindow().apply { open("saltee", "sale", anchor = 10) }
        w.onSelectionUpdate(oldSelStart = 9, newSelStart = 10, newSelEnd = 10, candidatesEnd = 10)
        w.onSelectionUpdate(oldSelStart = 10, newSelStart = 11, newSelEnd = 11, candidatesEnd = 11)
        assertTrue(w.isOpen)
        assertFalse(w.record!!.confirmed)
        w.onSelectionUpdate(oldSelStart = 11, newSelStart = 10, newSelEnd = 10, candidatesEnd = noComposing)
        assertTrue(w.record!!.confirmed)
    }

    @Test
    fun `selection closes the window`() {
        val w = openWindow()
        w.onSelectionUpdate(10, 5, 10, noComposing)
        assertFalse(w.isOpen)
    }

    @Test
    fun `backspace with a selection does not undo`() {
        val w = openWindow()
        assertNull(w.consumeForBackspace(hasSelection = true, cursorNow = 10))
        assertFalse(w.isOpen)
    }

    @Test
    fun `backspace with the real cursor away from the anchor does not undo`() {
        val w = openWindow()
        assertNull(w.consumeForBackspace(hasSelection = false, cursorNow = 7))
    }

    @Test
    fun `unknown real cursor still allows the undo`() {
        val w = openWindow()
        assertNotNull(w.consumeForBackspace(hasSelection = false, cursorNow = -1))
    }

    @Test
    fun `unknown anchor is learned from the first update without composing`() {
        val w = openWindow(anchor = -1)
        w.onSelectionUpdate(9, 10, 10, candidatesEnd = 9)  // atrasado, con composing
        assertEquals(-1, w.record!!.anchor)
        w.onSelectionUpdate(9, 10, 10, noComposing)
        assertEquals(10, w.record!!.anchor)
        assertTrue(w.record!!.confirmed)
        w.onSelectionUpdate(10, 4, 4, noComposing)
        assertFalse(w.isOpen)
    }

    @Test
    fun `close drops the record`() {
        val w = openWindow()
        w.close()
        assertFalse(w.isOpen)
        assertNull(w.consumeForBackspace(hasSelection = false, cursorNow = 10))
    }

    @Test
    fun `updates with no window open do nothing`() {
        val w = AutocorrectUndoWindow()
        w.onSelectionUpdate(0, 5, 5, noComposing)
        assertFalse(w.isOpen)
    }

    @Test
    fun `a composing update after the echo closes the window`() {
        // Tras el eco ya no llegan avisos atrasados (llegan en orden): un composing
        // nuevo solo lo pudo crear otro, así que no se puede seguir deshaciendo.
        val w = openWindow()
        w.onSelectionUpdate(10, 10, 10, noComposing)
        assertTrue(w.record!!.confirmed)
        w.onSelectionUpdate(oldSelStart = 10, newSelStart = 10, newSelEnd = 10, candidatesEnd = 10)
        assertFalse(w.isOpen)
    }
}
