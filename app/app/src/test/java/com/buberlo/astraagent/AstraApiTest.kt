package com.buberlo.astraagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AstraApiTest {
    @Test
    fun bootstrapCommand_mentions_termux() {
        val cmd = "curl -fsSL https://raw.githubusercontent.com/buberlo/astra-agent-stack/main/termux/bootstrap.sh | bash"
        assertTrue(cmd.contains("bootstrap.sh"))
        assertEquals("bash", cmd.substringAfterLast("| ").trim())
    }
}