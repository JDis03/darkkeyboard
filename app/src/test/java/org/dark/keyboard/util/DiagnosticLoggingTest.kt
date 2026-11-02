package org.dark.keyboard.util

import android.content.Context
import org.dark.keyboard.SimpleKeyboard
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import timber.log.Timber

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21, 33], manifest = Config.NONE)
class DiagnosticLoggingTest {
    @Test fun `disabled logging installs no trees`() {
        val before = Timber.forest()
        val owner = DiagnosticLogging.install(ApplicationProvider.getApplicationContext<Context>(), false)
        assertNull(owner)
        assertEquals(before, Timber.forest())
    }

    @Test fun `debug owner filters both sinks and removes only its own trees`() {
        val other = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {}
        }
        Timber.plant(other)
        val before = Timber.forest()
        val owner = requireNotNull(DiagnosticLogging.install(ApplicationProvider.getApplicationContext<Context>(), true))
        try {
            assertEquals(before.size + 2, Timber.forest().size)
            ShadowLog.clear()
            Timber.tag("DiagnosticTest").d("filtered-debug")
            Timber.tag("DiagnosticTest").i("allowed-info")
            owner.fileTree.sensitiveModeActive = true
            Timber.tag("DiagnosticTest").e("filtered-sensitive")
            val messages = ShadowLog.getLogsForTag("DiagnosticTest").map { it.msg }
            assertEquals(listOf("allowed-info"), messages)
            owner.close()
            owner.close()
            assertEquals(before, Timber.forest())
            assertTrue(owner.fileTree.awaitClosed(5000))
        } finally {
            owner.close()
            Timber.uproot(other)
        }
    }

    @Test fun `recreated owners do not duplicate trees`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val before = Timber.forest()
        repeat(3) {
            val owner = requireNotNull(DiagnosticLogging.install(context, true))
            assertEquals(before.size + 2, Timber.forest().size)
            owner.close()
            assertTrue(owner.fileTree.awaitClosed(5000))
            assertEquals(before, Timber.forest())
        }
    }

    @Test fun `custom key labels and XML never reach even unfiltered log sinks`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val messages = mutableListOf<String>()
        val collector = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) { messages += message }
        }
        val sentinel = "PRIVATE_LAYOUT_SENTINEL"
        val xml = """<Keyboard xmlns:android="http://schemas.android.com/apk/res/android" android:keyWidth="100%p" android:keyHeight="50dp"><Row><Key android:keyLabel="$sentinel" android:codes="113" /></Row></Keyboard>"""
        Timber.plant(collector)
        try {
            val keyboard = SimpleKeyboard.fromXml(context, xml.byteInputStream(), 720, 1200)
            assertEquals(sentinel, keyboard.allKeys.single().label)
            assertFalse(messages.any { it.contains(sentinel) || it.contains("code=113") || it.contains("<Keyboard") })
        } finally {
            Timber.uproot(collector)
        }
    }
}
