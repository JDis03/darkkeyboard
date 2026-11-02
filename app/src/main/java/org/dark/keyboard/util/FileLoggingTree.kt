package org.dark.keyboard.util

import android.content.Context
import android.util.Log
import timber.log.Timber
import java.io.File
import java.io.Writer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Best-effort diagnostic logs. Producers never open, stat, write or flush files. */
class FileLoggingTree internal constructor(
    private val logDir: File,
    private val openWriter: (File) -> Writer = { it.bufferedWriter() },
    private val maxFileSizeBytes: Long = MAX_FILE_SIZE_BYTES
) : Timber.Tree() {
    constructor(context: Context) : this(File(context.cacheDir, "logs"))

    private sealed class Command {
        class Entry(val epoch: Long, val time: Long, val priority: Int, val tag: String?, val message: String) : Command()
    }

    companion object {
        internal const val QUEUE_CAPACITY = 128
        private const val MAX_MESSAGE_LENGTH = 4096
        private const val MAX_FILE_SIZE_BYTES = 5L * 1024 * 1024
    }

    private val queue = ArrayBlockingQueue<Command>(QUEUE_CAPACITY)
    private val closed = AtomicBoolean(false)
    private val clearRequested = AtomicBoolean(false)
    private val privacyEpoch = AtomicLong(0)
    @Volatile private var sensitive = false
    var sensitiveModeActive: Boolean
        get() = sensitive
        set(value) {
            // Invalidate queued entries even if the sensitive field ends before they drain.
            privacyEpoch.incrementAndGet()
            sensitive = value
        }

    @Volatile private var currentLogFile: File? = null
    // Everything below is worker-owned, including date formatting and byte accounting.
    private var writer: Writer? = null
    private var writtenBytes = 0L
    private val worker = Thread({ runWriter() }, "DarkKeyboard-logs").apply {
        isDaemon = true
        start()
    }

    public override fun isLoggable(tag: String?, priority: Int): Boolean =
        priority >= Log.INFO && !sensitive && !closed.get()

    override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
        val epoch = privacyEpoch.get()
        if (!isLoggable(tag, priority)) return
        // Timber already incorporates a throwable into message. Do not append it twice.
        // Drop newest under pressure: logging must never back-pressure the keyboard.
        queue.offer(Command.Entry(epoch, System.currentTimeMillis(), priority,
            tag?.take(128), message.take(MAX_MESSAGE_LENGTH)))
    }

    private fun runWriter() {
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        try {
            while (!closed.get() || queue.isNotEmpty() || clearRequested.get()) {
                if (clearRequested.getAndSet(false)) {
                    closeWriter()
                    try {
                        getLogFiles().forEach { it.delete() }
                        currentLogFile = null
                    } catch (_: Exception) { /* A failed clear must not stop the worker. */ }
                }
                val command = queue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                try {
                    when (command) {
                        is Command.Entry -> {
                            if (sensitive || command.epoch != privacyEpoch.get()) continue
                            val level = when (command.priority) {
                                Log.INFO -> "I"
                                Log.WARN -> "W"
                                Log.ERROR -> "E"
                                Log.ASSERT -> "A"
                                else -> "?"
                            }
                            val line = "[${format.format(Date(command.time))}] $level/${command.tag ?: "DarkIME"}: ${command.message}\n"
                            if (writer == null || writtenBytes >= maxFileSizeBytes) createFile()
                            writer?.write(line)
                            writtenBytes += line.toByteArray(Charsets.UTF_8).size
                            // Flush once per drained batch, never on the producer thread.
                            if (queue.isEmpty()) writer?.flush()
                        }
                    }
                } catch (_: Exception) {
                    // Never recursively log logger errors, or retry from the UI thread.
                    closeWriter()
                }
            }
        } finally {
            closeWriter()
        }
    }

    private fun createFile() {
        closeWriter()
        logDir.mkdirs()
        val file = File.createTempFile("darkime_", ".log", logDir)
        writer = openWriter(file)
        currentLogFile = file
        writtenBytes = 0
        getLogFiles().filter { it != file }.drop(4).forEach { it.delete() }
    }

    private fun closeWriter() {
        try { writer?.close() } catch (_: Exception) { /* Diagnostics are best effort. */ }
        writer = null
    }

    /** Non-blocking: drain accepted entries and close on the owner thread. Idempotent. */
    fun close() { closed.set(true) }

    // Settings-only inspection APIs; never used from the typing path.
    fun getLogFiles(): List<File> = logDir.listFiles { file ->
        file.name.startsWith("darkime_") && file.name.endsWith(".log")
    }?.sortedByDescending { it.lastModified() } ?: emptyList()

    fun getCurrentLogFile(): File? = currentLogFile

    fun getTotalLogSizeMB(): Double = getLogFiles().sumOf { it.length() } / (1024.0 * 1024.0)

    fun clearAllLogs() {
        if (closed.get()) return
        privacyEpoch.incrementAndGet()
        queue.clear()
        // Control requests cannot compete with/drop behind the bounded data queue.
        clearRequested.set(true)
    }

    /** Test-only wait; production close deliberately never joins the writer. */
    internal fun awaitClosed(timeoutMillis: Long): Boolean {
        worker.join(timeoutMillis)
        return !worker.isAlive
    }
}
