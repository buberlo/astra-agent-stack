package com.buberlo.astraagent

import com.buberlo.astraagent.data.AstraJobEvent
import com.buberlo.astraagent.data.AstraJsonParser
import com.buberlo.astraagent.data.SseFrame
import com.buberlo.astraagent.viewmodel.JobUiState
import com.buberlo.astraagent.viewmodel.SetupUiState
import com.buberlo.astraagent.viewmodel.applyJobEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class JobStreamResumeTest {
    @Test
    fun jobFramesCarrySeqFromSseId() {
        val ev = AstraJsonParser.parseJobEventFrame(SseFrame("7", "progress", """{"phase":"download","percent":42.5,"message":"m"}"""))
        assertEquals(7, ev?.seq)
        val done = AstraJsonParser.parseJobEventFrame(SseFrame(null, "done", """{"status":"completed","exit_code":0}"""))
        assertEquals(0, done?.seq)
    }

    @Test
    fun applyJobEventUpdatesOnlyKnownJobs() {
        val state = SetupUiState(activeJobs = mapOf("j" to JobUiState(jobId = "j", kind = "download", title = "t")))
        val progressed = applyJobEvent(state, "j", AstraJobEvent.Progress("download", 50f, "half", 3))
        assertEquals(50f, progressed.activeJobs.getValue("j").percent)
        val done = applyJobEvent(progressed, "j", AstraJobEvent.Done("completed", 0, 4))
        assertEquals("completed", done.activeJobs.getValue("j").status)
        assertEquals(100f, done.activeJobs.getValue("j").percent)
        assertSame(done, applyJobEvent(done, "other", AstraJobEvent.Log("x")))
    }
}
