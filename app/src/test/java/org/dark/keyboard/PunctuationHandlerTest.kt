package org.dark.keyboard

import android.view.inputmethod.InputConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Integration tests for PunctuationHandler.
 *
 * These tests verify the EXACT sequence of InputConnection calls
 * that the punctuation handler should make.
 *
 * Bug history: typing "text" + "!" used to result in just "!"
 * because composingWord was cleared before being read.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class PunctuationHandlerTest {

    /**
     * Verifies that the handler:
     * 1. Calls finishComposingText() (commits underlined text)
     * 2. Calls commitText with the punctuation char ONLY
     * 3. Does NOT duplicate composing word
     */
    @Test
    fun `Standard mode - commits only the punctuation char, no duplication`() {
        val ic = mock<InputConnection>()

        PunctuationHandler.commit(
            ic = ic,
            punctuationChar = "!",
            composingWord = "text",  // already in IC via setComposingText + finishComposingText
            useComposing = true,    // Standard mode
            isTerminalMode = false,
        )

        // Verify exact sequence:
        verify(ic, times(1)).beginBatchEdit()
        verify(ic, times(1)).finishComposingText()
        verify(ic, times(1)).commitText("!", 1)  // ONLY the char, not "text!"
        verify(ic, times(1)).endBatchEdit()

        // CRITICAL: should NOT commit composingWord
        verify(ic, never()).commitText(eq("text!"), any())
        verify(ic, never()).commitText(eq("text"), any())
    }

    /**
     * WebView defensive path: if composingWord is non-empty AND !useComposing,
     * it means the composing buffer has letters not in IC (shouldn't happen
     * but defensive). Handler should commit composingWord + char.
     */
    @Test
    fun `Defensive path - commits composingWord + char when useComposing is false and composingWord is non-empty`() {
        val ic = mock<InputConnection>()

        PunctuationHandler.commit(
            ic = ic,
            punctuationChar = "!",
            composingWord = "buf",   // letter buffer that wasn't in IC
            useComposing = false,    // WebView mode
            isTerminalMode = false,
        )

        verify(ic, times(1)).finishComposingText()
        verify(ic, times(1)).commitText("buf!", 1)  // composingWord + char
    }

    /**
     * Normal WebView path: composingWord is empty (each letter committed
     * individually via CommitDirect). Just commit punctuation char.
     */
    @Test
    fun `WebView mode - empty composingWord commits only char`() {
        val ic = mock<InputConnection>()

        PunctuationHandler.commit(
            ic = ic,
            punctuationChar = ".",
            composingWord = "",      // WebView flow leaves this empty
            useComposing = false,    // WebView mode
            isTerminalMode = false,
        )

        verify(ic, times(1)).finishComposingText()
        verify(ic, times(1)).commitText(".", 1)
    }

    /**
     * The call sequence must be:
     * beginBatchEdit → finishComposingText → commitText → endBatchEdit
     * This prevents the app from seeing intermediate states.
     */
    @Test
    fun `call order - batchEdit wraps finishComposingText and commitText`() {
        val ic = mock<InputConnection>()

        PunctuationHandler.commit(
            ic = ic,
            punctuationChar = ",",
            composingWord = "word",
            useComposing = true,
            isTerminalMode = false,
        )

        inOrder(ic) {
            verify(ic).beginBatchEdit()
            verify(ic).finishComposingText()
            verify(ic).commitText(",", 1)
            verify(ic).endBatchEdit()
        }
    }
}