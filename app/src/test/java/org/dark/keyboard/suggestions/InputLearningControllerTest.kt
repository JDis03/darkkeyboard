package org.dark.keyboard.suggestions

import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21, 33], manifest = Config.NONE)
class InputLearningControllerTest {
    private val controller = InputLearningController()
    private val engine = RecordingEngine()

    @Test fun `no active editor means no context reads or learning`() {
        assertNull(controller.beginAction().captureText { fail("Must not read context"); "secret" })
        controller.beginAction().onSuggestionAccepted(engine, "secret") { fail("Must not read context"); "secret" }
        assertTrue(engine.events.isEmpty())
    }

    @Test fun `password Enter and accepted suggestion never read learning context`() {
        controller.startInput(editor(password = true))
        assertNull(controller.beginAction().captureText { fail("Must not query password editor"); "secret" })
        controller.beginAction().onSuggestionAccepted(engine, "secret") { fail("Must not query password editor"); "secret" }
        assertTrue(engine.events.isEmpty())
    }

    @Test fun `incognito leaves predictions usable but forbids learning`() {
        controller.startInput(editor(noPersonalization = true))
        assertEquals(listOf("static"), engine.getSuggestions("st"))
        assertNull(controller.beginAction().captureText { fail("Must not read private context"); "secret" })
        controller.beginAction().onSuggestionAccepted(engine, "static") { fail("Must not read private context"); "secret" }
        assertTrue(engine.events.isEmpty())
    }

    @Test fun `ordinary Enter capture and accepted suggestion still learn`() {
        controller.startInput(editor())
        val request = controller.beginAction().captureText { "normal text" }
        assertNotNull(request)
        requireNotNull(request).learn(engine)
        controller.beginAction().onSuggestionAccepted(engine, "word") { "normal context" }
        assertEquals(listOf("normal text", "normal context word"), engine.events)
    }

    @Test fun `finish input revokes queued captures and blocks further reads`() {
        controller.startInput(editor())
        val request = requireNotNull(controller.beginAction().captureText { "old editor" })
        controller.finishInput()
        request.learn(engine)
        assertNull(controller.beginAction().captureText { fail("Editor has finished"); "secret" })
        assertTrue(engine.events.isEmpty())
    }

    @Test fun `return to a normal editor cannot reactivate a previous request`() {
        controller.startInput(editor())
        val stale = requireNotNull(controller.beginAction().captureText { "stale text" })
        controller.startInput(editor(password = true))
        controller.startInput(editor())
        stale.learn(engine)
        requireNotNull(controller.beginAction().captureText { "fresh text" }).learn(engine)
        assertEquals(listOf("fresh text"), engine.events)
    }

    @Test fun `queued worker checks original permission at execution time`() {
        val executor = Executors.newSingleThreadExecutor()
        val release = CountDownLatch(1)
        try {
            controller.startInput(editor())
            val request = requireNotNull(controller.beginAction().captureText { "queued text" })
            executor.submit { check(release.await(5, TimeUnit.SECONDS)) }
            val learning = executor.submit { request.learn(engine) }
            controller.startInput(editor(noPersonalization = true))
            controller.startInput(editor())
            release.countDown()
            learning.get(5, TimeUnit.SECONDS)
            assertTrue(engine.events.isEmpty())
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    @Test fun `missing context does not create a learning request`() {
        controller.startInput(editor())
        assertNull(controller.beginAction().captureText { null })
    }

    @Test fun `editor change during capture cannot return a stale request`() {
        controller.startInput(editor())
        val request = controller.beginAction().captureText {
            controller.startInput(editor(password = true))
            "stale text"
        }
        assertNull(request)
    }

    @Test fun `editor change during context read cannot forward a suggestion`() {
        controller.startInput(editor())
        controller.beginAction().onSuggestionAccepted(engine, "word") {
            controller.startInput(editor())
            "stale context"
        }
        assertTrue(engine.events.isEmpty())
    }

    @Test fun `request string representation does not contain captured text`() {
        controller.startInput(editor())
        val request = requireNotNull(controller.beginAction().captureText { "private captured value" })
        assertFalse(request.toString().contains("private captured value"))
    }

    @Test fun `blocked editor never queries its InputConnection for learning`() {
        val ic = mock<InputConnection>()
        for (info in listOf(editor(password = true), editor(noPersonalization = true))) {
            controller.startInput(info)
            assertNull(controller.beginAction().captureText { ic.getTextBeforeCursor(200, 0)?.toString() })
            controller.beginAction().onSuggestionAccepted(engine, "word") {
                ic.getTextBeforeCursor(50, 0)?.toString().orEmpty()
            }
        }
        verifyNoInteractions(ic)
        assertTrue(engine.events.isEmpty())
    }

    @Test fun `worker learns immutable snapshot without reading InputConnection again`() {
        val ic = mock<InputConnection>()
        val mutableText = StringBuilder("original context")
        whenever(ic.getTextBeforeCursor(200, 0)).thenReturn(mutableText)
        controller.startInput(editor())
        val request = requireNotNull(controller.beginAction().captureText { ic.getTextBeforeCursor(200, 0)?.toString() })
        mutableText.clear().append("changed context")
        val executor = Executors.newSingleThreadExecutor()
        try {
            executor.submit { request.learn(engine) }.get(5, TimeUnit.SECONDS)
            assertEquals(listOf("original context"), engine.events)
            verify(ic, times(1)).getTextBeforeCursor(200, 0)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun `restarting the same ordinary editor also revokes its previous requests`() {
        val info = editor()
        controller.startInput(info)
        val previous = requireNotNull(controller.beginAction().captureText { "previous session" })
        controller.startInput(info)
        previous.learn(engine)
        requireNotNull(controller.beginAction().captureText { "new session" }).learn(engine)
        assertEquals(listOf("new session"), engine.events)
    }

    @Test fun `an edit cannot borrow learning permission from the next editor`() {
        for (origin in listOf(editor(noPersonalization = true), editor())) {
            val ic = mock<InputConnection>()
            controller.startInput(origin)
            val action = controller.beginAction() // Same boundary as onSuggestionClick/handleKey.
            whenever(ic.commitText("chosen ", 1)).thenAnswer {
                controller.startInput(editor())
                true
            }

            // Editing must still run even if the original editor forbids learning.
            ic.commitText("chosen ", 1)
            action.onSuggestionAccepted(engine, "chosen") {
                ic.getTextBeforeCursor(50, 0)?.toString().orEmpty()
            }
            assertNull(action.captureText { ic.getTextBeforeCursor(200, 0)?.toString() })

            verify(ic).commitText("chosen ", 1)
            verify(ic, never()).getTextBeforeCursor(any(), any())
            assertTrue(engine.events.isEmpty())
        }
    }

    @Test fun `action handle is reused until editor lifecycle changes`() {
        val initial = controller.beginAction()
        assertSame(initial, controller.beginAction())
        controller.startInput(editor())
        val active = controller.beginAction()
        assertNotSame(initial, active)
        assertSame(active, controller.beginAction())
        controller.finishInput()
        assertNotSame(active, controller.beginAction())
    }

    // Intentionally does not enforce permissions: the controller must not forward forbidden text.
    private class RecordingEngine : SuggestionEngine {
        val events = mutableListOf<String>()
        override val engineName = "Recording"
        override fun getSuggestions(textBeforeCursor: String, maxResults: Int) = listOf("static")
        override fun getAutoCorrectionCandidate(typedWord: String, textBefore: String) =
            AutoCorrectionCandidate(typedWord, false, 0f)

        override fun learnFromText(text: String, session: LearningSession) {
            events += text
        }

        override fun onSuggestionAccepted(suggestion: String, context: String, session: LearningSession) {
            events += "$context $suggestion"
        }
    }

    private fun editor(password: Boolean = false, noPersonalization: Boolean = false) = EditorInfo().apply {
        packageName = "com.example.notes"
        inputType = InputType.TYPE_CLASS_TEXT or
            if (password) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_NORMAL
        imeOptions = if (noPersonalization) EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING else 0
    }
}
