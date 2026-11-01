package org.dark.keyboard.suggestions

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.dark.keyboard.AppInputProfile

/**
 * Revocable permission to learn from one editor, never a process-wide on/off flag.
 * Unknown and sensitive editors fail closed. Only a snapshot of the policy is
 * retained; the mutable EditorInfo and InputConnection never leave the UI thread.
 */
class LearningSession private constructor(private val permitted: Boolean) {
    private var active = true

    /** Revocation and learning are ordered: no new operation can start after revoke returns. */
    @Synchronized
    fun revoke() {
        active = false
    }

    /** Keep operations small: context capture or history mutation, never inference or disk I/O. */
    @Synchronized
    fun <T> ifAllowed(operation: () -> T): T? =
        if (permitted && active) operation() else null

    companion object {
        fun blocked() = LearningSession(false)

        fun fromEditor(info: EditorInfo?): LearningSession {
            if (info == null) return blocked()
            if (info.inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) {
                return blocked()
            }
            // Constants are inlined, so the privacy request is respected on API 21+ too.
            if (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0) {
                return blocked()
            }
            // Browsers may still show suggestions with these flags; retaining their
            // contents is a separate, deliberately more conservative decision.
            val constrained = InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE
            if (info.inputType and constrained != 0) return blocked()

            // Covers text passwords (including visible/web), terminals, URI/email/filter.
            // Do not reject all DIRECT profiles: normal Discord/Docs fields do not
            // use composing, but still permit suggestions and ordinary learning.
            return LearningSession(AppInputProfile.classify(info).useSuggestions)
        }
    }
}
