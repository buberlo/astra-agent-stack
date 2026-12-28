package com.buberlo.astraagent

import com.buberlo.astraagent.data.AstraJsonParser
import com.buberlo.astraagent.data.JobSummary
import com.buberlo.astraagent.viewmodel.JobUiState
import com.buberlo.astraagent.viewmodel.SetupUiState
import com.buberlo.astraagent.viewmodel.daemonJobTitle
import com.buberlo.astraagent.viewmodel.jobsToReattach
import com.buberlo.astraagent.viewmodel.withReattachedJobs
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JobReattachTest {
    private val download = JobSummary("j1", "download-model", "qwen3-4b", "running", 42f, "1.2 GB", "download")

    @Test
    fun parsesJobListWithNullableFields() {
        val jobs = AstraJsonParser.parseJobSummaryList(
            JSONArray("""[{"id":"j1","kind":"download-model","target":"qwen3-4b","status":"running","progress":42.0,"message":"m","phase":null},
                {"id":"j2","kind":"bootstrap","target":null,"status":"running","progress":0,"message":null,"phase":"setup"},{"kind":"x"}]"""),
        )
        assertEquals(2, jobs.size)
        assertEquals("qwen3-4b", jobs[0].target)
        assertEquals("", jobs[0].phase)
        assertNull(jobs[1].target)
        assertEquals("", jobs[1].message)
    }

    @Test
    fun reattachesOnlyUnknownRunningJobsAndRestoresDownloadLock() {
        val known = SetupUiState(activeJobs = mapOf("j2" to JobUiState(jobId = "j2", kind = "bootstrap", title = "t")))
        val candidates = jobsToReattach(known, listOf(download, download.copy(id = "j2"), download.copy(id = "j3", status = "failed")))
        assertEquals(listOf("j1"), candidates.map { it.id })
        val state = withReattachedJobs(known, candidates)
        val job = state.activeJobs.getValue("j1")
        assertEquals("Download qwen3-4b", job.title)
        assertEquals(42f, job.percent)
        assertEquals("j1", state.downloadingModels["qwen3-4b"])
    }

    @Test
    fun titlesForKnownKinds() {
        assertEquals("Build llama-server", daemonJobTitle("install-llama", null))
        assertEquals("Bootstrap Stack", daemonJobTitle("bootstrap", null))
    }
}
