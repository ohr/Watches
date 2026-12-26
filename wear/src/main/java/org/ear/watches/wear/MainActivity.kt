package org.ear.watches.wear

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val requestedWatchId = MutableStateFlow<String?>(null)

    // Play Services brings an old Fragment library along, but this activity has no fragments.
    @SuppressLint("InvalidFragmentVersionForActivityResult")
    private val askForNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val timing = (application as WearApplication).timing
        if (savedInstanceState == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            askForNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { timing.keepFresh() }
        }
        readWatchId(intent)
        setContent {
            val requested by requestedWatchId.collectAsStateWithLifecycle()
            WearApp(timing, requested, onOpened = { requestedWatchId.value = null })
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readWatchId(intent)
    }

    private fun readWatchId(intent: Intent) {
        requestedWatchId.value = intent.getStringExtra(EXTRA_WATCH_ID)
        // Only once: not again when the activity is recreated with the same intent.
        intent.removeExtra(EXTRA_WATCH_ID)
    }

    companion object {
        /** The athlete to open (from the tile or the watch face). */
        const val EXTRA_WATCH_ID = "watch_id"

        fun intent(context: Context, watchId: String): Intent =
            Intent(context, MainActivity::class.java).putExtra(EXTRA_WATCH_ID, watchId)
    }
}
