package org.ear.watches.wear

import android.content.Context
import androidx.core.content.edit
import kotlinx.serialization.json.Json
import org.ear.watches.diagnostics.Diag
import org.ear.watches.remote.RemoteClient

/** Keeps the actions the phone has not confirmed yet, and the last state it sent. */
class RemotePreferences(context: Context) : RemoteClient.Store {

    private val preferences = context.getSharedPreferences("remote", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    override fun load(): RemoteClient.Saved? {
        val text = preferences.getString(KEY, null) ?: return null
        return runCatching { json.decodeFromString<RemoteClient.Saved>(text) }
            .onFailure { Diag.w(TAG, "Discarding unreadable state", it) }
            .getOrNull()
    }

    override fun save(saved: RemoteClient.Saved) {
        preferences.edit { putString(KEY, json.encodeToString(RemoteClient.Saved.serializer(), saved)) }
    }

    private companion object {
        const val TAG = "RemotePreferences"
        const val KEY = "saved"
    }
}
