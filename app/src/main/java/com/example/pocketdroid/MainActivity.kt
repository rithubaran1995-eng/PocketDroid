package com.example.pocketdroid

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import com.example.pocketdroid.ui.PocketDroidAppUi
import com.example.pocketdroid.ui.theme.PocketDroidTheme
import com.example.pocketdroid.ui.viewmodel.PocketDroidViewModelFactory
import kotlinx.coroutines.flow.MutableStateFlow

internal fun resolveIncomingBackupUri(
    action: String?,
    dataUri: String?,
    streamUri: String?,
): String? {
    val candidate = when (action) {
        Intent.ACTION_VIEW -> dataUri?.takeIf { it.isNotBlank() }
        Intent.ACTION_SEND -> streamUri?.takeIf { it.isNotBlank() }
        else -> null
    } ?: return null
    val trimmed = candidate.trim()
    return if (trimmed.startsWith("content://", ignoreCase = true)) trimmed else null
}

fun extractIncomingBackupUri(intent: Intent?): Uri? {
    if (intent == null) return null
    val streamUri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
    val resolved = resolveIncomingBackupUri(
        action = intent.action,
        dataUri = intent.data?.toString(),
        streamUri = streamUri?.toString(),
    ) ?: return null
    val uri = resolved.toUri()
    return if (uri.scheme.equals("content", ignoreCase = true)) uri else null
}

class MainActivity : ComponentActivity() {

    private val incomingBackupUri = MutableStateFlow<Uri?>(null)

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ ->
        // Permission result affects notification visibility only; supervisor continues regardless.
    }

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (savedInstanceState == null) {
            handleIncomingBackupIntent(intent)
        }

        val appContainer = (application as PocketDroidApp).container
        val viewModelFactory = PocketDroidViewModelFactory(appContainer)

        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            PocketDroidTheme {
                PocketDroidAppUi(
                    widthSizeClass = windowSizeClass.widthSizeClass,
                    viewModelFactory = viewModelFactory,
                    incomingBackupUri = incomingBackupUri,
                    onIncomingBackupConsumed = { incomingBackupUri.value = null },
                    onRequestNotificationPermission = ::requestNotificationPermissionIfNeeded,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingBackupIntent(intent)
    }

    private fun handleIncomingBackupIntent(targetIntent: Intent?) {
        val uri = extractIncomingBackupUri(targetIntent) ?: return
        incomingBackupUri.value = uri
        // Clear consumed action/data so configuration changes (e.g., rotation) never re-trigger the dialog.
        targetIntent?.action = null
        targetIntent?.data = null
        targetIntent?.removeExtra(Intent.EXTRA_STREAM)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
