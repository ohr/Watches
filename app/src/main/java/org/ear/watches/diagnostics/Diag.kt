package org.ear.watches.diagnostics

import android.util.Log

/**
 * App-wide entry point for diagnostic logging. Without an installed [log] (unit tests, or before
 * the app has set it up) only warnings and errors go to logcat.
 *
 * Messages are built lazily, so logging costs nothing while the diagnostic log is off. Do not
 * log personal data: no athlete or run names (watch ids are fine).
 */
object Diag {
    @Volatile var log: DiagnosticLog? = null

    val isEnabled: Boolean get() = log?.enabled == true

    inline fun d(tag: String, message: () -> String) {
        if (isEnabled) {
            log?.log(DiagnosticLog.Level.DEBUG, tag, message())
        }
    }

    inline fun i(tag: String, message: () -> String) {
        if (isEnabled) {
            log?.log(DiagnosticLog.Level.INFO, tag, message())
        }
    }

    fun w(tag: String, message: String, error: Throwable? = null) {
        Log.w(tag, message, error)
        log?.log(DiagnosticLog.Level.WARN, tag, message, error)
    }

    fun e(tag: String, message: String, error: Throwable? = null) {
        Log.e(tag, message, error)
        log?.log(DiagnosticLog.Level.ERROR, tag, message, error)
    }
}
