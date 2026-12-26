package org.ear.watches.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.ear.watches.R
import java.io.File

/**
 * Diagnostics for testers (Android side): the diagnostic log, crash files, the reasons Android
 * gives for earlier process exits, and sending all of it as a report via the share sheet.
 * Everything stays on the device until the user sends a report.
 */
class Diagnostics(private val context: Context) {

    private val root = File(context.filesDir, "diagnostics")
    val log = DiagnosticLog(File(root, "log"), monotonicMillis = SystemClock::elapsedRealtime)
    private val crashes = CrashRecorder(File(root, "crashes"), log)
    private val exits = ExitHistory(File(root, "exits"))

    private val _unexpectedExit = MutableStateFlow<ExitRecord?>(null)

    /** The last crash or freeze found at start, until the user answered the report prompt. */
    val unexpectedExit: StateFlow<ExitRecord?> = _unexpectedExit.asStateFlow()

    /** Starts logging (as soon as enabled) and recording crashes. Call first in onCreate. */
    fun install() {
        Diag.log = log
        crashes.install()
    }

    /** Looks at how the app ended before (blocking, call off the main thread). */
    fun checkPreviousExits() {
        val records = try {
            context.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(context.packageName, 0, MAX_EXIT_RECORDS)
                .map(::toRecord)
        } catch (e: RuntimeException) {
            Diag.w(TAG, "Could not read exit reasons", e)
            return
        }
        val fresh = exits.takeNew(records)
        fresh.forEach { Diag.i(TAG) { "Previous exit: ${ExitHistory.describe(it)}" } }
        fresh.lastOrNull { it.isUnexpected }?.let { _unexpectedExit.value = it }
    }

    fun dismissUnexpectedExit() {
        _unexpectedExit.value = null
    }

    /** True if there is anything to send. */
    fun hasData(): Boolean = allFiles().isNotEmpty()

    /** Deletes the log, crash and exit files. */
    fun clear() {
        log.clear()
        crashes.clear()
        exits.clear()
    }

    /** Packs [info] and all files into a zip and opens the share sheet for it. */
    fun shareReport(activityContext: Context, info: String) {
        try {
            log.flush()
            // In the cache directory, which the app's FileProvider shares.
            val zip = File(context.cacheDir, "coach-stopwatch-diagnostics.zip")
            DiagnosticReport.write(zip, info, allFiles())
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", zip)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_SUBJECT, activityContext.getString(R.string.diagnostics_report_subject))
                putExtra(Intent.EXTRA_TEXT, info)
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activityContext.startActivity(
                Intent.createChooser(send, activityContext.getString(R.string.diagnostics_send))
            )
        } catch (e: Exception) {
            Diag.w(TAG, "Could not share the diagnostic report", e)
            Toast.makeText(activityContext, R.string.share_error_toast, Toast.LENGTH_SHORT).show()
        }
    }

    private fun allFiles(): List<File> = log.files() + crashes.files() + exits.files()

    private fun toRecord(info: ApplicationExitInfo): ExitRecord = ExitRecord(
        timestampMillis = info.timestamp,
        reason = info.reason,
        reasonName = reasonName(info.reason),
        description = info.description,
        importance = info.importance,
        // ANR traces are text; a native crash's trace is a binary tombstone, not useful here.
        trace = if (info.reason == ApplicationExitInfo.REASON_ANR) readTrace(info) else null
    )

    private fun readTrace(info: ApplicationExitInfo): String? = try {
        info.traceInputStream?.bufferedReader()?.use { reader ->
            val buffer = CharArray(MAX_TRACE_CHARS)
            val read = reader.read(buffer)
            if (read > 0) String(buffer, 0, read) else null
        }
    } catch (e: Exception) {
        Diag.w(TAG, "Could not read ANR trace", e)
        null
    }

    companion object {
        private const val TAG = "Diagnostics"
        private const val MAX_EXIT_RECORDS = 10
        private const val MAX_TRACE_CHARS = 256 * 1024

        fun reasonName(reason: Int): String = when (reason) {
            ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
            ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
            ApplicationExitInfo.REASON_CRASH -> "CRASH"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
            ApplicationExitInfo.REASON_ANR -> "ANR"
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
            ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
            ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
            ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
            ApplicationExitInfo.REASON_OTHER -> "OTHER"
            // Added in Android 13/14 (REASON_FREEZER, REASON_PACKAGE_STATE_CHANGE, REASON_PACKAGE_UPDATED).
            14 -> "FREEZER"
            15 -> "PACKAGE_STATE_CHANGE"
            16 -> "PACKAGE_UPDATED"
            else -> "REASON_$reason"
        }
    }
}
