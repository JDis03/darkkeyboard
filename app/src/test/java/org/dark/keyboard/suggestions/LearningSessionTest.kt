package org.dark.keyboard.suggestions

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21, 33], manifest = Config.NONE)
class LearningSessionTest {
    @Test fun `ordinary text and non-composing text remain eligible`() {
        for (pkg in listOf("com.example.notes", "com.android.chrome", "com.discord", "com.google.android.apps.docs")) {
            assertEquals(pkg, true, LearningSession.fromEditor(editor(pkg = pkg)).ifAllowed { true })
        }
    }

    @Test fun `missing editor and default permission fail closed`() {
        assertNull(LearningSession.blocked().ifAllowed { fail("Must not execute") })
        assertNull(LearningSession.fromEditor(null).ifAllowed { fail("Must not execute") })
        assertNull(LearningSession.fromEditor(EditorInfo()).ifAllowed { fail("Must not execute") })
    }

    @Test fun `all text password variations are denied even in browsers`() {
        for (variation in listOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        )) {
            val info = editor(InputType.TYPE_CLASS_TEXT or variation, pkg = "com.android.chrome")
            assertNull(LearningSession.fromEditor(info).ifAllowed { fail("Password must not learn") })
        }
    }

    @Test fun `PIN and all non-text inputs are denied`() {
        for (type in listOf(
            InputType.TYPE_NULL,
            InputType.TYPE_CLASS_NUMBER,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_PHONE,
            InputType.TYPE_CLASS_DATETIME
        )) {
            assertNull(LearningSession.fromEditor(editor(type)).ifAllowed { fail("Non-text must not learn") })
        }
    }

    @Test fun `URI email and filter inputs are denied`() {
        for (variation in listOf(
            InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_FILTER
        )) {
            assertNull(LearningSession.fromEditor(editor(InputType.TYPE_CLASS_TEXT or variation))
                .ifAllowed { fail("Constrained input must not learn") })
        }
    }

    @Test fun `terminal text profiles are denied`() {
        for (pkg in listOf("com.termux", "com.darkssh.client", "com.darkrdp.client")) {
            assertNull(LearningSession.fromEditor(editor(pkg = pkg)).ifAllowed { fail("Terminal must not learn") })
        }
    }

    @Test fun `no personalization flag is respected alongside an IME action`() {
        val info = editor(options = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        assertNull(LearningSession.fromEditor(info).ifAllowed { fail("Private editor must not learn") })
        assertEquals(true, LearningSession.fromEditor(editor(options = EditorInfo.IME_ACTION_DONE))
            .ifAllowed { true })
    }

    @Test fun `browser suggestion exceptions do not authorize constrained learning`() {
        for (flag in listOf(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE)) {
            val info = editor(InputType.TYPE_CLASS_TEXT or flag, pkg = "com.android.chrome")
            assertNull(LearningSession.fromEditor(info).ifAllowed { fail("Must not retain constrained text") })
        }
    }

    @Test fun `permission is a snapshot and revocation cannot be reversed`() {
        val info = editor()
        val session = LearningSession.fromEditor(info)
        info.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        assertEquals(true, session.ifAllowed { true }) // The original editor policy is immutable.
        session.revoke()
        info.imeOptions = 0
        assertNull(session.ifAllowed { fail("Revoked permission must stay revoked") })
        assertEquals(true, LearningSession.fromEditor(info).ifAllowed { true })
    }

    @Test
    @Config(sdk = [33])
    fun `revocation orders with an in-flight operation and rejects subsequent work`() {
        val session = LearningSession.fromEditor(editor())
        val executor = Executors.newFixedThreadPool(2)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val revoking = CountDownLatch(1)
        val revoked = CountDownLatch(1)
        val order = Collections.synchronizedList(mutableListOf<String>())
        try {
            val learning = executor.submit {
                session.ifAllowed {
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    order += "learned"
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val closing = executor.submit {
                revoking.countDown()
                session.revoke()
                order += "revoked"
                revoked.countDown()
            }
            assertTrue(revoking.await(5, TimeUnit.SECONDS))
            assertFalse("Revocation must wait for the authorized operation", revoked.await(100, TimeUnit.MILLISECONDS))
            release.countDown()
            learning.get(5, TimeUnit.SECONDS)
            closing.get(5, TimeUnit.SECONDS)
            assertEquals(listOf("learned", "revoked"), order)
            assertNull(session.ifAllowed { fail("No work may start after revocation") })
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    private fun editor(
        type: Int = InputType.TYPE_CLASS_TEXT,
        options: Int = 0,
        pkg: String = "com.example.notes"
    ) = EditorInfo().apply {
        inputType = type
        imeOptions = options
        packageName = pkg
    }
}
