package org.dark.keyboard.suggestions

import android.view.inputmethod.EditorInfo

/** UI-thread owner of editor learning. Every asynchronous request retains its original permission. */
class InputLearningController {
    private var action = Action(LearningSession.blocked())

    fun startInput(info: EditorInfo?) {
        action.revoke()
        action = Action(LearningSession.fromEditor(info))
    }

    fun finishInput() {
        action.revoke()
        action = Action(LearningSession.blocked())
    }

    /** Capture at the START of an input action, before any calls to the editor. */
    fun beginAction(): Action = action

    // Reused for the lifetime of an editor: capturing permission does not allocate per keystroke.
    class Action internal constructor(private val permission: LearningSession) {
        internal fun revoke() = permission.revoke()

        fun onSuggestionAccepted(
            engine: SuggestionEngine,
            suggestion: String,
            readContext: () -> String
        ) {
            val context = permission.ifAllowed(readContext) ?: return
            // Editor calls can re-enter lifecycle callbacks, including during the read.
            permission.ifAllowed {
                engine.onSuggestionAccepted(suggestion, context, permission)
            }
        }

        /** Called on Main. Denied or obsolete actions must not query the editor for learning. */
        fun captureText(readText: () -> String?): Request? {
            val text = permission.ifAllowed(readText) ?: return null
            return permission.ifAllowed { Request(text, permission) }
        }
    }

    // Not a data class: its default toString must never expose captured text.
    class Request internal constructor(
        private val text: String,
        private val permission: LearningSession
    ) {
        fun learn(engine: SuggestionEngine) {
            permission.ifAllowed { engine.learnFromText(text, permission) }
        }
    }
}
