package com.motionsalt.agent.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** A5: Notification & battery exemption checks/pop-ups, adapted directly from MotionSalt-Upscaler. */
fun notificationsGranted(ctx: Context): Boolean =
    Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

fun batteryExempt(ctx: Context): Boolean = runCatching {
    ctx.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) ?: false
}.getOrDefault(false)

fun batteryExemptionIntent(packageName: String): Intent =
    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))

data class BackgroundPermissionControls(
    val notifications: Boolean,
    val battery: Boolean,
    val askNotifications: () -> Unit,
    val askBattery: () -> Unit,
)

@Composable
fun rememberBackgroundPermissionControls(): BackgroundPermissionControls {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var notif by remember { mutableStateOf(notificationsGranted(ctx)) }
    var battery by remember { mutableStateOf(batteryExempt(ctx)) }
    var askedNotifOnce by remember { mutableStateOf(false) }

    fun refresh() {
        notif = notificationsGranted(ctx)
        battery = batteryExempt(ctx)
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        refresh()
    }
    val batteryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refresh()
    }
    val settingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refresh()
    }

    return BackgroundPermissionControls(
        notifications = notif,
        battery = battery,
        askNotifications = {
            if (Build.VERSION.SDK_INT >= 33 && !askedNotifOnce &&
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                askedNotifOnce = true
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                runCatching { settingsLauncher.launch(intent) }
                    .onFailure {
                        runCatching {
                            settingsLauncher.launch(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null)),
                            )
                        }
                    }
            }
        },
        askBattery = {
            // Direct Android system pop-up dialog (not a trip to App Details Settings).
            runCatching { batteryLauncher.launch(batteryExemptionIntent(ctx.packageName)) }
                .onFailure {
                    runCatching { batteryLauncher.launch(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                }
        },
    )
}
