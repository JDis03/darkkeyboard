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