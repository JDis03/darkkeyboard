package org.dark.keyboard

import android.view.inputmethod.InputConnection

/**
 * Handles punctuation key events on the IME.
 *
 * Extracted from [DarkIME2.handleKey] for testability — the original logic
 * was inline in a 420-line function with no unit test coverage.
 *
 * Contract (verified by [PunctuationHandlerTest]):
 * - Always wraps the operation in begin/endBatchEdit to prevent the app
 *   from seeing intermediate states.
 * - Always finishes the active composing text BEFORE committing the new char.
 * - The composing text is assumed to already be in the InputConnection
 *   (via setComposingText + finishComposingText in handleLetter).
 *   Therefore the only thing we need to commit is the punctuation char.
 *
 * The `useComposing=false, composingWord.isNotEmpty()` case is a defensive
 * path for WebView fallback; in the typical WebView flow, `composingWord`
 * is empty (each letter committed individually via [AutocorrectEngine.CommitDirect]).
 */
object PunctuationHandler {

    /**
     * Commit a punctuation character, properly handling composing state.
     *
     * @param ic the active InputConnection (must not be null)
     * @param punctuationChar the punctuation character to insert (1 char)
     * @param composingWord the current internal composing word (from getComposing).
     *   Pass "" if there is no active composing. Must be obtained BEFORE
     *   autocorrect.onFinishComposing() is called.
     * @param useComposing whether the current profile uses setComposingText.
     *   When false, the composingWord (if non-empty) is in our internal
     *   buffer only, not in the IC.
     * @param isTerminalMode whether we are in terminal mode (shadow buffer)
     */
    fun commit(
        ic: InputConnection,
        punctuationChar: String,
        composingWord: String,
        useComposing: Boolean,
        isTerminalMode: Boolean,
    ) {
        ic.beginBatchEdit()
        ic.finishComposingText()

        // Determine what text to commit:
        // - Standard mode (useComposing=true): composingWord is already in IC.
        //   We only commit the punctuation char to avoid duplication.
        // - WebView defensive: composingWord is in our internal buffer.
        //   We commit composingWord + char to ensure text reaches the IC.
        // - WebView normal: composingWord is empty (letters committed individually).
        //   We commit only the char.
        val needsComposingCommit = composingWord.isNotEmpty() && !useComposing
        val textToCommit = if (needsComposingCommit) composingWord + punctuationChar else punctuationChar

        ic.commitText(textToCommit, 1)
        ic.endBatchEdit()
    }
}