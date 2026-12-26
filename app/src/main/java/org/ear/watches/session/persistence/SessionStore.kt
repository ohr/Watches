package org.ear.watches.session.persistence

import org.ear.watches.diagnostics.Diag
import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.ear.watches.session.DeviceInfo
import org.ear.watches.session.sync.SyncSample
import org.ear.watches.session.timeline.SessionTimeline
import org.ear.watches.session.transport.HostEndpoint
import java.io.File
import java.io.IOException

/**
 * A shared-watches session as saved on disk, so it continues after the app was closed or killed.
 *
 * Local times (events recorded here, sync samples) belong to the boot in [bootCount]; after a
 * reboot the device's clock has restarted and they no longer mean anything.
 */
@Serializable
data class SessionSnapshot(
    val version: Int = CURRENT_VERSION,
    val bootCount: Int?,
    val isHost: Boolean,
    val sessionId: String,
    val self: DeviceInfo,
    /** Client: where the host was reached last (tried first when reconnecting). */
    val endpoint: HostEndpoint? = null,
    val timeline: SessionTimeline.Snapshot,
    /** Client: clock-sync samples (on this boot's clock). */
    val samples: List<SyncSample> = emptyList()
) {
    companion object {
        const val CURRENT_VERSION = 1
    }
}

/** Where the current session is kept between app starts. */
interface SessionStore {
    suspend fun load(): SessionSnapshot?
    suspend fun save(snapshot: SessionSnapshot)
    suspend fun clear()
}

/**
 * [SessionStore] in one JSON file, written atomically (a crash while writing keeps the old file).
 * Separate from the stopwatch state, which keeps being saved as usual.
 */
class FileSessionStore(private val file: File) : SessionStore {

    constructor(context: Context) : this(File(context.applicationContext.filesDir, "shared_session.json"))

    private val atomicFile = AtomicFile(file)

    override suspend fun load(): SessionSnapshot? = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext null
        runCatching { json.decodeFromString(SessionSnapshot.serializer(), atomicFile.readFully().decodeToString()) }
            .onFailure { Diag.w(TAG, "Discarding unreadable shared session", it) }
            .getOrNull()
            ?.takeIf { it.version == SessionSnapshot.CURRENT_VERSION }
    }

    override suspend fun save(snapshot: SessionSnapshot): Unit = withContext(Dispatchers.IO) {
        val bytes = json.encodeToString(SessionSnapshot.serializer(), snapshot).encodeToByteArray()
        try {
            val stream = atomicFile.startWrite()
            try {
                stream.write(bytes)
                atomicFile.finishWrite(stream)
            } catch (e: IOException) {
                atomicFile.failWrite(stream)
                throw e
            }
        } catch (e: IOException) {
            Diag.w(TAG, "Failed to save shared session", e)
        }
    }

    override suspend fun clear(): Unit = withContext(Dispatchers.IO) { atomicFile.delete() }

    companion object {
        private const val TAG = "FileSessionStore"
        internal val json = Json { ignoreUnknownKeys = true }
    }
}
