package com.dengying.player.ui.platform

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import com.dengying.player.ui.UiDepsHolder

private const val KEY_NOTIF_ASKED = "download_notif_asked_v1"

@Composable
actual fun rememberDownloadPermissionGate(): (() -> Unit) -> Unit {
    val context = androidx.compose.ui.platform.LocalContext.current
    val pendingAction = remember { java.util.concurrent.atomic.AtomicReference<(() -> Unit)?>(null) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ ->
        pendingAction.getAndSet(null)?.invoke()
    }
    val gate = remember(launcher, context) {
        { action: () -> Unit ->
            if (
                Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
            ) {
                action()
            } else {
                val kv = UiDepsHolder.get().keyValueStore
                val asked = kv?.getString(KEY_NOTIF_ASKED, "0") == "1"
                if (!asked) {
                    kv?.putString(KEY_NOTIF_ASKED, "1", sync = false)
                    pendingAction.set(action)
                    launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    action()
                }
            }
        }
    }
    return gate
}
