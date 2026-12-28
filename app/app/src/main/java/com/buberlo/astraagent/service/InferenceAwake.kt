package com.buberlo.astraagent.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** Shared by the service and both activities on the main thread. */
internal object InferenceAwake {
    private val _status = MutableStateFlow<String?>(null)
    val status = _status.asStateFlow()
    private val visibleWindows = MutableStateFlow(0)
    val notificationNeeded = combine(status, visibleWindows) { work, windows ->
        work != null && windows == 0
    }.distinctUntilChanged()
    private var stopped = false

    fun update(work: String?) {
        if (work == null) stopped = false
        _status.value = work.takeUnless { stopped }
    }

    fun stopForCurrentRun() {
        stopped = true
        _status.value = null
    }

    fun windowStarted() { visibleWindows.value++ }
    fun windowStopped() { visibleWindows.value-- }
}
