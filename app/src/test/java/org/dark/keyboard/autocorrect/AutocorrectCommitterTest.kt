package org.dark.keyboard.autocorrect

import android.text.Selection
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.InputConnection
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Tests de [AutocorrectCommitter]: aplicar la corrección del espacio y deshacerla.
 *
 * Los tests "editor real" usan un BaseInputConnection de framework con su propio
 * Editable, así que comprueban el texto y el cursor resultantes, no solo la
 * secuencia de llamadas.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class AutocorrectCommitterTest {

    private fun newEditor(): BaseInputConnection =
        BaseInputConnection(View(ApplicationProvider.getApplicationContext()), true)

    /** Editor con [committed] ya escrito y [composing] como palabra en composición. */
    private fun editorWith(committed: String, composing: String): BaseInputConnection {
        val ic = newEditor()
        if (committed.isNotEmpty()) ic.commitText(committed, 1)
        ic.setComposingText(composing, 1)
        return ic
    }

    private fun BaseInputConnection.text() = editable.toString()
    private fun BaseInputConnection.cursor() = Selection.getSelectionStart(editable)

    // ── applyCorrection, editor real ─────────────────────────────────────

    @Test
    fun `correction replaces the composing word and adds the space`() {
        val ic = editorWith("hola ", "salte")

        assertTrue(AutocorrectCommitter.applyCorrection(ic, "salte", "sale"))

        assertEquals("hola sale ", ic.text())
        assertEquals(10, ic.cursor())
    }

    @Test
    fun `correction past 1000 characters lands on the right word`() {
        // Antes: la posición salía de getTextBeforeCursor(1000).length, que se
        // recorta a 1000, y replaceText corregía otro tramo del texto.
        val prefix = "palabra ".repeat(200)  // 1600 caracteres
        val ic = editorWith(prefix, "salte")

        assertTrue(AutocorrectCommitter.applyCorrection(ic, "salte", "sale"))

        assertEquals(prefix + "sale ", ic.text())
        assertEquals(prefix.length + 5, ic.cursor())
    }

    @Test
    fun `correction is skipped when the field does not hold the composing word`() {
        // El motor cree que la palabra es "salte" pero el campo tiene otra cosa.
        val ic = editorWith("hola ", "salto")

        assertFalse(AutocorrectCommitter.applyCorrection(ic, "salte", "sale"))

        assertEquals("hola salto", ic.text())
        assertEquals(10, ic.cursor())
    }

    @Test
    fun `correction in the middle of the text only touches the word before the cursor`() {
        val ic = newEditor()
        ic.commitText("hola  mundo", 1)
        Selection.setSelection(ic.editable, 5)
        ic.setComposingText("salte", 1)
        assertEquals("hola salte mundo", ic.text())

        assertTrue(AutocorrectCommitter.applyCorrection(ic, "salte", "sale"))

        assertEquals("hola sale  mundo", ic.text())
        assertEquals(10, ic.cursor())
    }

    // ── undo, editor real ────────────────────────────────────────────────

    private fun correctedEditor(): Pair<BaseInputConnection, AutocorrectUndoWindow.Record> {
        val ic = editorWith("hola ", "salte")
        AutocorrectCommitter.applyCorrection(ic, "salte", "sale")
        return ic to AutocorrectUndoWindow.Record(original = "salte", corrected = "sale", anchor = 10)
    }

    @Test
    fun `undo restores what the user typed without the space`() {
        val (ic, record) = correctedEditor()

        assertTrue(AutocorrectCommitter.undo(ic, record))

        assertEquals("hola salte", ic.text())
        assertEquals(10, ic.cursor())
    }

    @Test
    fun `undo past 1000 characters restores the right word`() {
        val prefix = "palabra ".repeat(200)
        val ic = editorWith(prefix, "salte")
        AutocorrectCommitter.applyCorrection(ic, "salte", "sale")

        assertTrue(AutocorrectCommitter.undo(ic, AutocorrectUndoWindow.Record("salte", "sale", -1)))

        assertEquals(prefix + "salte", ic.text())
    }

    @Test
    fun `undo is refused after punctuation was typed`() {
        // Caso "sale ," del informe: la coma va después del espacio.
        val (ic, record) = correctedEditor()
        ic.commitText(",", 1)

        assertFalse(AutocorrectCommitter.undo(ic, record))

        assertEquals("hola sale ,", ic.text())
    }

    @Test
    fun `undo is refused after the cursor moved`() {
        val (ic, record) = correctedEditor()
        Selection.setSelection(ic.editable, 4)

        assertFalse(AutocorrectCommitter.undo(ic, record))

        assertEquals("hola sale ", ic.text())
    }

    @Test
    fun `undo is refused with a selection`() {
        val (ic, record) = correctedEditor()
        Selection.setSelection(ic.editable, 5, 10)

        assertFalse(AutocorrectCommitter.undo(ic, record))

        assertEquals("hola sale ", ic.text())
    }

    @Test
    fun `undo ignores a composing region left before the correction`() {
        // BaseInputConnection.deleteSurroundingText borra antes del inicio de la
        // región de composición, no antes del cursor. Sin terminarla primero se
        // borraba "hola " y se reemplazaba "sale" por "salte".
        val (ic, record) = correctedEditor()
        ic.setComposingRegion(5, 9)

        assertTrue(AutocorrectCommitter.undo(ic, record))

        assertEquals("hola salte", ic.text())
        assertEquals(10, ic.cursor())
    }

    @Test
    fun `correction is refused with a selection`() {
        val ic = editorWith("hola ", "salte")
        Selection.setSelection(ic.editable, 0, 4)

        assertFalse(AutocorrectCommitter.applyCorrection(ic, "salte", "sale"))

        assertEquals("hola salte", ic.text())
    }

    // ── secuencia de llamadas (mock) ─────────────────────────────────────

    @Test
    fun `applyCorrection call order inside one batch edit`() {
        val ic = mock<InputConnection>()
        whenever(ic.getTextBeforeCursor(5, 0)).thenReturn("salte")
        whenever(ic.deleteSurroundingText(5, 0)).thenReturn(true)

        assertTrue(AutocorrectCommitter.applyCorrection(ic, "salte", "sale"))

        inOrder(ic) {
            verify(ic).beginBatchEdit()
            verify(ic).finishComposingText()
            verify(ic).getTextBeforeCursor(5, 0)
            verify(ic).deleteSurroundingText(5, 0)
            verify(ic).commitText(eq("sale "), eq(1))
            verify(ic).endBatchEdit()
        }
    }

    @Test
    fun `applyCorrection mismatch deletes nothing and still closes the batch`() {
        val ic = mock<InputConnection>()
        whenever(ic.getTextBeforeCursor(5, 0)).thenReturn("xalte")

        assertFalse(AutocorrectCommitter.applyCorrection(ic, "salte", "sale"))

        verify(ic, never()).deleteSurroundingText(any(), any())
        verify(ic, never()).commitText(any(), any())
        verify(ic).endBatchEdit()
    }

    @Test
    fun `applyCorrection stops when the editor refuses the delete`() {
        val ic = mock<InputConnection>()
        whenever(ic.getTextBeforeCursor(5, 0)).thenReturn("salte")
        whenever(ic.deleteSurroundingText(5, 0)).thenReturn(false)

        assertFalse(AutocorrectCommitter.applyCorrection(ic, "salte", "sale"))

        verify(ic, never()).commitText(any(), any())
        verify(ic).endBatchEdit()
    }

    @Test
    fun `applyCorrection with empty words does nothing`() {
        val ic = mock<InputConnection>()

        assertFalse(AutocorrectCommitter.applyCorrection(ic, "", "sale"))
        assertFalse(AutocorrectCommitter.applyCorrection(ic, "salte", ""))

        verify(ic, never()).beginBatchEdit()
    }

    @Test
    fun `undo call order inside one batch edit`() {
        val ic = mock<InputConnection>()
        whenever(ic.getTextBeforeCursor(5, 0)).thenReturn("sale ")
        whenever(ic.deleteSurroundingText(5, 0)).thenReturn(true)

        assertTrue(AutocorrectCommitter.undo(ic, AutocorrectUndoWindow.Record("salte", "sale", 10)))

        inOrder(ic) {
            verify(ic).beginBatchEdit()
            verify(ic).finishComposingText()
            verify(ic).getTextBeforeCursor(5, 0)
            verify(ic).deleteSurroundingText(5, 0)
            verify(ic).commitText(eq("salte"), eq(1))
            verify(ic).endBatchEdit()
        }
    }

    @Test
    fun `undo mismatch leaves the text alone`() {
        val ic = mock<InputConnection>()
        whenever(ic.getTextBeforeCursor(5, 0)).thenReturn("ale ,")

        assertFalse(AutocorrectCommitter.undo(ic, AutocorrectUndoWindow.Record("salte", "sale", 10)))

        verify(ic, never()).deleteSurroundingText(any(), any())
        verify(ic, never()).commitText(any(), any())
        verify(ic).endBatchEdit()
    }
}
