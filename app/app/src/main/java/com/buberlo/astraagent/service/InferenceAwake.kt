package com.buberlo.astraagent.service

import com.buberlo.astraagent.data.DaemonStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal fun DaemonStatus.activeWork(fallback: () -> String?): String? = when {
    benchmarkRunning -> "Benchmark running"
    runningTasks > 0 -> "Task running"
    llamaServer.isProcessing -> "Inference running"
    else -> fallback()
}

/** Shared by the service and both activities on the main thread. */
internal object InferenceAwake {
    private val _status = MutableStateFlow<String?>(null)
    val status = _status.asStateFlow()
    private val visibleWindows = MutableStateFlow(0)
    private val lockedOrOff = MutableStateFlow(false)
    enum class NotificationMode { NONE, BACKGROUND, LOCKED }

    val notificationMode = combine(status, visibleWindows, lockedOrOff) { work, windows, locked ->
        when {
            work == null -> NotificationMode.NONE
            locked -> NotificationMode.LOCKED
            windows == 0 -> NotificationMode.BACKGROUND
            else -> NotificationMode.NONE
        }
    }.distinctUntilChanged()
    val notificationNeeded = notificationMode.map { it != NotificationMode.NONE }.distinctUntilChanged()
    private var stopped = false

    fun update(work: String?, lockedOrScreenOff: Boolean = false) {
        if (work == null) stopped = false
        lockedOrOff.value = lockedOrScreenOff
        _status.value = work.takeUnless { stopped }
    }

    fun stopForCurrentRun() {
        stopped = true
        _status.value = null
    }

    fun windowStarted() { visibleWindows.value++ }
    fun windowStopped() { visibleWindows.value-- }
}
