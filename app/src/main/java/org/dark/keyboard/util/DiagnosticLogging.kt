package org.dark.keyboard.util

import android.content.Context
import android.util.Log
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean

/** Own only our trees; do not accumulate trees across service restarts or uproot other owners. */
class DiagnosticLogging private constructor(val fileTree: FileLoggingTree) {
    private val closed = AtomicBoolean(false)
    private val logcatTree = object : Timber.Tree() {
        override fun isLoggable(tag: String?, priority: Int) = fileTree.isLoggable(tag, priority)

        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
            if (isLoggable(tag, priority)) Log.println(priority, tag ?: "DarkIME", message)
        }
    }

    init {
        Timber.plant(fileTree)
        Timber.plant(logcatTree)
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        // Idempotent, also stops Logcat immediately via the shared closed flag.
        fileTree.close()
        Timber.uproot(fileTree)
        Timber.uproot(logcatTree)
    }

    companion object {
        fun install(context: Context, enabled: Boolean): DiagnosticLogging? =
            if (enabled) DiagnosticLogging(FileLoggingTree(context)) else null
    }
}
