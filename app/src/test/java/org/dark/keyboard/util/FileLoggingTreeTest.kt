package org.dark.keyboard.util

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.io.StringWriter
import java.io.Writer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21, 33], manifest = Config.NONE)
class FileLoggingTreeTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun finish(tree: FileLoggingTree) {
        tree.close()
        assertTrue("Writer did not terminate", tree.awaitClosed(5000))
    }

    @Test fun `construction and idle close create no log files`() {
        val directory = File(temporary.root, "not-created")
        val tree = FileLoggingTree(directory)
        finish(tree)
        assertFalse(directory.exists())
    }

    @Test fun `debug and verbose are rejected before opening a writer`() {
        var opened = false
        val tree = FileLoggingTree(temporary.root, { opened = true; StringWriter() })
        tree.d("debug")
        tree.v("verbose")
        finish(tree)
        assertFalse(opened)
    }

    @Test fun `accepted diagnostics drain in order on the worker including close`() {
        val sink = RecordingWriter()
        val caller = Thread.currentThread()
        var opener: Thread? = null
        val tree = FileLoggingTree(temporary.root, { opener = Thread.currentThread(); sink })
        tree.i("first")
        tree.w("second")
        tree.e("third")
        finish(tree)
        val text = sink.text.toString()
        assertTrue(text.indexOf("first") < text.indexOf("second"))
        assertTrue(text.indexOf("second") < text.indexOf("third"))
        assertNotSame(caller, opener)
        assertTrue(sink.threads.all { it !== caller })
        assertTrue(sink.closed)
        assertTrue(sink.flushes > 0)
    }

    @Test fun `slow disk saturates bounded queue without blocking producer or close`() {
        val sink = RecordingWriter(blockFirstWrite = true)
        val tree = FileLoggingTree(temporary.root, { sink })
        try {
            tree.i("in-flight")
            assertTrue(sink.entered.await(5, TimeUnit.SECONDS))
            // These run on the test thread while disk is blocked. A blocking put/write
            // would prevent reaching release, failing the test timeout.
            repeat(FileLoggingTree.QUEUE_CAPACITY * 4) { tree.i("queued-%d", it) }
            tree.close()
            tree.close()
            assertFalse(sink.closed)
        } finally {
            sink.release.countDown()
            finish(tree)
        }
        assertEquals(FileLoggingTree.QUEUE_CAPACITY + 1, sink.text.toString().lineSequence().count { it.isNotEmpty() })
        assertFalse(sink.text.toString().contains("queued-128"))
    }

    @Test fun `sensitive fields suppress entries and invalidate queued old diagnostics`() {
        val sink = RecordingWriter(blockFirstWrite = true)
        val tree = FileLoggingTree(temporary.root, { sink })
        try {
            tree.i("already-running")
            assertTrue(sink.entered.await(5, TimeUnit.SECONDS))
            tree.i("old-queued")
            tree.sensitiveModeActive = true
            tree.i("private-entry")
            tree.sensitiveModeActive = false
            tree.i("fresh-entry")
        } finally {
            sink.release.countDown()
            finish(tree)
        }
        assertFalse(sink.text.toString().contains("old-queued"))
        assertFalse(sink.text.toString().contains("private-entry"))
        assertTrue(sink.text.toString().contains("fresh-entry"))
    }

    @Test fun `clear is serialized off producer and removes historical files`() {
        val old = File(temporary.root, "darkime_old.log").apply { writeText("old diagnostic") }
        val unrelated = File(temporary.root, "keep.txt").apply { writeText("keep") }
        val sink = RecordingWriter(blockFirstWrite = true)
        val caller = Thread.currentThread()
        val tree = FileLoggingTree(temporary.root, { sink })
        try {
            tree.i("in-flight")
            assertTrue(sink.entered.await(5, TimeUnit.SECONDS))
            tree.i("discard-on-clear")
            tree.clearAllLogs()
            assertTrue(old.exists()) // Worker still blocked; caller did not delete.
        } finally {
            sink.release.countDown()
            finish(tree)
        }
        assertFalse(old.exists())
        assertTrue(unrelated.exists())
        assertFalse(sink.text.toString().contains("discard-on-clear"))
        assertTrue(sink.threads.all { it !== caller })
        assertNull(tree.getCurrentLogFile())
    }

    @Test fun `disk failure does not escape or kill subsequent diagnostics`() {
        var attempts = 0
        val sink = RecordingWriter()
        val tree = FileLoggingTree(temporary.root, {
            if (attempts++ == 0) throw IOException("synthetic open failure")
            sink
        })
        tree.i("lost")
        tree.i("survives")
        finish(tree)
        assertTrue(sink.text.toString().contains("survives"))
    }

    @Test fun `clear request survives saturated concurrent producers`() {
        val old = File(temporary.root, "darkime_old.log").apply { writeText("old diagnostic") }
        val sink = RecordingWriter(blockFirstWrite = true)
        val tree = FileLoggingTree(temporary.root, { sink })
        val producers = Executors.newFixedThreadPool(4)
        val start = CountDownLatch(1)
        try {
            tree.i("blocked")
            assertTrue(sink.entered.await(5, TimeUnit.SECONDS))
            repeat(FileLoggingTree.QUEUE_CAPACITY) { tree.i("full-queue") }
            val tasks = (1..4).map {
                producers.submit {
                    check(start.await(5, TimeUnit.SECONDS))
                    repeat(512) { tree.i("concurrent") }
                }
            }
            start.countDown()
            repeat(32) { tree.clearAllLogs() }
            tasks.forEach { it.get(5, TimeUnit.SECONDS) }
            assertTrue(old.exists())
        } finally {
            start.countDown()
            producers.shutdownNow()
            sink.release.countDown()
            finish(tree)
        }
        assertFalse("Control request must not be dropped with data entries", old.exists())
    }

    @Test fun `rotation bounds retained files and inspection matches disk`() {
        val tree = FileLoggingTree(temporary.root, maxFileSizeBytes = 1)
        repeat(12) { tree.i("entry-%d", it) }
        finish(tree)
        val files = tree.getLogFiles()
        assertEquals(5, files.size)
        assertEquals(files.map { it.lastModified() }.sortedDescending(), files.map { it.lastModified() })
        assertTrue(files.contains(tree.getCurrentLogFile()))
        assertEquals(files.sumOf { it.length() } / (1024.0 * 1024.0), tree.getTotalLogSizeMB(), 0.000001)
        assertTrue(files.all { it.readText().contains("entry-") })
    }

    @Test fun `closed logger rejects all further operations`() {
        val sink = RecordingWriter()
        val tree = FileLoggingTree(temporary.root, { sink })
        tree.i("before-close")
        finish(tree)
        val before = sink.text.toString()
        tree.i("after-close")
        tree.clearAllLogs()
        tree.close()
        assertEquals(before, sink.text.toString())
        assertFalse(tree.isLoggable(null, android.util.Log.ERROR))
    }

    @Test fun `oversized diagnostics are truncated to bound retained memory`() {
        val sink = RecordingWriter()
        val tree = FileLoggingTree(temporary.root, { sink })
        tree.i("x".repeat(10000) + "end-marker")
        finish(tree)
        assertFalse(sink.text.toString().contains("end-marker"))
        assertTrue(sink.text.toString().length < 4200)
    }

    @Test fun `tag severity and exception survive asynchronous Timber dispatch once`() {
        val tree = FileLoggingTree(temporary.root)
        Timber.plant(tree)
        try {
            Timber.tag("SyntheticTag").e(IllegalStateException("synthetic exception"), "synthetic error")
        } finally {
            Timber.uproot(tree)
            finish(tree)
        }
        val content = requireNotNull(tree.getCurrentLogFile()).readText()
        assertTrue(content.contains("E/SyntheticTag: synthetic error"))
        assertTrue(content.contains("IllegalStateException"))
        assertEquals(1, Regex("synthetic exception").findAll(content).count())
    }

    private class RecordingWriter(private val blockFirstWrite: Boolean = false) : Writer() {
        val text = StringWriter()
        val threads = mutableListOf<Thread>()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var flushes = 0
        @Volatile var closed = false
        private var first = true

        override fun write(chars: CharArray, offset: Int, length: Int) {
            threads += Thread.currentThread()
            if (first && blockFirstWrite) {
                first = false
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
            text.write(chars, offset, length)
        }
        override fun flush() { threads += Thread.currentThread(); flushes++ }
        override fun close() { threads += Thread.currentThread(); closed = true }
    }
}
