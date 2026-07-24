package org.dark.keyboard.util

import android.view.inputmethod.InputConnection
import org.dark.keyboard.autocorrect.AutocorrectEngine
import org.junit.Assert.assertEquals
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
}