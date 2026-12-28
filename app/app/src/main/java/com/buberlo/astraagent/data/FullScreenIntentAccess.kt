package com.buberlo.astraagent.data

import android.app.NotificationManager
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

fun Context.hasFullScreenIntentAccess(): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
        getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() == true

internal fun fullScreenSettingsIntents(packageName: String): List<Intent> {
    val uri = Uri.fromParts("package", packageName, null)
    return buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            add(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, uri))
        }
        add(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
    }
}

/** Opens the Android 14+ full-screen intent settings, falling back to app notification settings. */
fun Context.openFullScreenIntentSettings() = openFirstAvailable(fullScreenSettingsIntents(packageName))

private fun appInfoIntent(pkg: String) =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null))

fun Context.openAppInfo(pkg: String = packageName) = openFirstAvailable(listOf(appInfoIntent(pkg)))

fun Context.openBatterySettings() = openFirstAvailable(
    listOf(
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.fromParts("package", packageName, null)),
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        appInfoIntent(packageName),
    ),
)

fun Context.openNotificationSettings() = openFirstAvailable(
    listOf(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
        appInfoIntent(packageName),
    ),
)

private fun Context.openFirstAvailable(intents: List<Intent>) {
    // Only a non-Activity context needs NEW_TASK; from an Activity, Settings stays in our task so Back returns here.
    val newTask = findActivity() == null
    for (intent in intents) {
        try {
            startActivity(if (newTask) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) else intent)
            return
        } catch (_: ActivityNotFoundException) {
            // Some devices omit the dedicated settings screen.
        } catch (_: SecurityException) {
            // Some OEM builds refuse to open the dedicated settings screen.
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
