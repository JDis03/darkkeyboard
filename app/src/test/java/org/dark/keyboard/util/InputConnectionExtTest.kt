package org.dark.keyboard.util

import android.text.Selection
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.InputConnection
import android.view.inputmethod.SurroundingText
import org.dark.keyboard.autocorrect.AutocorrectEngine
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for [InputConnection] extensions used by DarkIME2.
 *
 * These extensions centralize the repetitive pattern of finishing composing
 * text on the InputConnection AND clearing autocorrect state.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class InputConnectionExtTest {

    private fun createEngineWithComposing(text: String): AutocorrectEngine {
        // We don't need a real engine — just a mock that returns the expected value
        return mock<AutocorrectEngine>().also { engine ->
            whenever(engine.getComposing()).thenReturn(text)
        }
    }

    // ── finishAutocorrectIfActive ─────────────────────────────────

    @Test
    fun `finishAutocorrectIfActive - calls finish when composing is non-empty`() {
        val ic = mock<InputConnection>()
        val engine = createEngineWithComposing("hello")

        ic.finishAutocorrectIfActive(engine)

        verify(engine, times(1)).onFinishComposing()
        verify(ic, times(1)).finishComposingText()
    }

    @Test
    fun `finishAutocorrectIfActive - skips finish when composing is empty`() {
        val ic = mock<InputConnection>()
        val engine = createEngineWithComposing("")

        ic.finishAutocorrectIfActive(engine)

        verify(engine, never()).onFinishComposing()
        verify(ic, never()).finishComposingText()
    }

    // ── finishAutocorrect (unconditional) ────────────────────────

    @Test
    fun `finishAutocorrect - always finishes regardless of composing`() {
        val ic = mock<InputConnection>()
        val engine = createEngineWithComposing("")

        ic.finishAutocorrect(engine)

        verify(engine, times(1)).onFinishComposing()
        verify(ic, times(1)).finishComposingText()
    }

    @Test
    fun `finishAutocorrect - finishes even when composing is non-empty`() {
        val ic = mock<InputConnection>()
        val engine = createEngineWithComposing("world")

        ic.finishAutocorrect(engine)

        verify(engine, times(1)).onFinishComposing()
        verify(ic, times(1)).finishComposingText()
    }

    // ── cursorPositionOrMinusOne ─────────────────────────────────

    @Test
    fun `cursorPositionOrMinusOne - offset plus collapsed selection`() {
        val ic = mock<InputConnection>()
        whenever(ic.getSurroundingText(0, 0, 0)).thenReturn(SurroundingText("", 0, 0, 1500))

        assertEquals(1500, ic.cursorPositionOrMinusOne())
    }

    @Test
    fun `cursorPositionOrMinusOne - unknown offset gives -1`() {
        val ic = mock<InputConnection>()
        whenever(ic.getSurroundingText(0, 0, 0)).thenReturn(SurroundingText("", 0, 0, -1))

        assertEquals(-1, ic.cursorPositionOrMinusOne())
    }

    @Test
    fun `cursorPositionOrMinusOne - selection gives -1`() {
        val ic = mock<InputConnection>()
        whenever(ic.getSurroundingText(0, 0, 0)).thenReturn(SurroundingText("abc", 0, 3, 10))

        assertEquals(-1, ic.cursorPositionOrMinusOne())
    }

    @Test
    fun `cursorPositionOrMinusOne - editor without surrounding text gives -1`() {
        val ic = mock<InputConnection>()
        whenever(ic.getSurroundingText(0, 0, 0)).thenReturn(null)

        assertEquals(-1, ic.cursorPositionOrMinusOne())
    }

    @Test
    @Config(sdk = [30])
    fun `cursorPositionOrMinusOne - before Android 12 gives -1 without asking`() {
        val ic = mock<InputConnection>()

        // En API 30 la interfaz no tiene getSurroundingText: llamarlo lanzaría
        // NoSuchMethodError y este test fallaría.
        assertEquals(-1, ic.cursorPositionOrMinusOne())
    }

    // ── deleteComposingAndFinish ─────────────────────────────────

    @Test
    fun `deleteComposingAndFinish - single composing letter is deleted, not committed`() {
        val ic = BaseInputConnection(View(ApplicationProvider.getApplicationContext()), true)
        ic.commitText("hola ", 1)
        ic.setComposingText("a", 1)
        val engine = createEngineWithComposing("")

        assertTrue(ic.deleteComposingAndFinish(engine))

        assertEquals("hola ", ic.editable.toString())
        assertEquals(5, Selection.getSelectionStart(ic.editable))
        verify(engine, times(1)).onFinishComposing()
    }

    @Test
    fun `deleteComposingAndFinish - finish alone would have kept the letter`() {
        // Comportamiento anterior: solo finishComposingText confirmaba la letra.
        val ic = BaseInputConnection(View(ApplicationProvider.getApplicationContext()), true)
        ic.commitText("hola ", 1)
        ic.setComposingText("a", 1)

        ic.finishComposingText()

        assertEquals("hola a", ic.editable.toString())
    }

    // ── cursorPositionOrProbe ────────────────────────────────────

    @Test
    fun `cursorPositionOrProbe - uses the real position when the editor gives it`() {
        val ic = mock<InputConnection>()
        whenever(ic.getSurroundingText(0, 0, 0)).thenReturn(SurroundingText("", 0, 0, 1500))

        assertEquals(1500, ic.cursorPositionOrProbe(100))
        verify(ic, never()).getTextBeforeCursor(100, 0)
    }

    @Test
    fun `cursorPositionOrProbe - short text gives its length`() {
        val ic = mock<InputConnection>()
        whenever(ic.getSurroundingText(0, 0, 0)).thenReturn(SurroundingText("", 0, 0, -1))
        whenever(ic.getTextBeforeCursor(100, 0)).thenReturn("hola sale ")

        assertEquals(10, ic.cursorPositionOrProbe(100))
    }

    @Test
    fun `cursorPositionOrProbe - text cut at the probe size gives -1`() {
        // Antes: getTextBeforeCursor(100).length = 100 se tomaba como posición
        // aunque el cursor estuviera en 1500.
        val ic = mock<InputConnection>()
        whenever(ic.getSurroundingText(0, 0, 0)).thenReturn(SurroundingText("", 0, 0, -1))
        whenever(ic.getTextBeforeCursor(100, 0)).thenReturn("x".repeat(100))

        assertEquals(-1, ic.cursorPositionOrProbe(100))
    }

    @Test
    fun `cursorPositionOrProbe - selection reported by the editor gives -1 without probing`() {
        // Sin offset pero con selección: el largo de getTextBeforeCursor daría una
        // posición colapsada falsa.
        val ic = mock<InputConnection>()
        whenever(ic.getSurroundingText(0, 0, 0)).thenReturn(SurroundingText("abc", 0, 3, -1))
        whenever(ic.getTextBeforeCursor(100, 0)).thenReturn("hola ")

        assertEquals(-1, ic.cursorPositionOrProbe(100))
        verify(ic, never()).getTextBeforeCursor(100, 0)
    }
}
