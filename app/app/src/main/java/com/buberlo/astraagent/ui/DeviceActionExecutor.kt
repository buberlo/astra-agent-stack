package com.buberlo.astraagent.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.widget.Toast
import com.buberlo.astraagent.data.DeviceActionProposal

/** Called exclusively by the confirmation card's explicit action button. */
fun Context.runDeviceAction(action: DeviceActionProposal): Boolean {
    fun feedback(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    try {
        val intent = when (action) {
            is DeviceActionProposal.Copy -> {
                val clipboard = getSystemService(ClipboardManager::class.java)
                if (clipboard == null) {
                    feedback("Clipboard unavailable")
                    return false
                }
                clipboard.setPrimaryClip(ClipData.newPlainText("Astra", action.text))
                feedback("Copied to clipboard")
                return true
            }
            is DeviceActionProposal.Alarm -> Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, action.hour)
                putExtra(AlarmClock.EXTRA_MINUTES, action.minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, action.message)
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            }
            is DeviceActionProposal.CalendarEvent -> Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).apply {
                putExtra(CalendarContract.Events.TITLE, action.title)
                putExtra(CalendarContract.Events.DESCRIPTION, action.description)
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, action.start)
                action.end?.let { putExtra(CalendarContract.EXTRA_EVENT_END_TIME, it) }
            }
            is DeviceActionProposal.Open -> {
                if (!DeviceActionProposal.validUrl(action.url)) {
                    feedback("Invalid web address")
                    return false
                }
                Intent(Intent.ACTION_VIEW, Uri.parse(action.url).normalizeScheme())
            }
            is DeviceActionProposal.Share -> Intent.createChooser(
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, action.text)
                    putExtra(Intent.EXTRA_SUBJECT, action.subject)
                },
                "Share text",
            )
        }
        startActivity(intent)
        return true
    } catch (_: ActivityNotFoundException) {
        feedback("No app can handle this action")
    } catch (_: SecurityException) {
        feedback("Android denied this action")
    }
    return false
}
