package com.buberlo.astraagent

import com.buberlo.astraagent.viewmodel.jobDoneMessage
import org.junit.Assert.assertEquals
import org.junit.Test

class JobDoneMessageTest {
    @Test
    fun surfacesLastLogLineOnFailure() {
        assertEquals("Completed", jobDoneMessage("completed", 0, "x"))
        assertEquals("Cancelled", jobDoneMessage("cancelled", 143, "x"))
        assertEquals(
            "Failed (exit 3): Not enough free storage",
            jobDoneMessage("failed", 3, "  Not enough free storage "),
        )
        assertEquals("Failed (exit 1)", jobDoneMessage("failed", 1, " "))
        assertEquals("Failed (exit 1)", jobDoneMessage("failed", 1, null))
    }
}
