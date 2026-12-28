package com.buberlo.astraagent

import com.buberlo.astraagent.data.AstraJsonParser
import com.buberlo.astraagent.data.LlamaServerStatus
import com.buberlo.astraagent.data.llamaAttachmentLabel
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LlamaAttachmentTest {
    private fun status(llama: String) =
        AstraJsonParser.parseStatus(JSONObject("""{"daemon": {"version": "1.5.0"}, "llama_server": $llama}""")).llamaServer

    @Test
    fun parsesOwnedPidAndAttachment() {
        val llama = status("""{"running": true, "pid": 4242, "attachment": "owned", "attached": false, "adopted": false}""")
        assertEquals(4242, llama.pid)
        assertEquals("owned", llama.attachment)
        assertFalse(llama.attached)
        assertFalse(llama.adopted)
        assertEquals("llama-server PID 4242 · owned", llamaAttachmentLabel(llama))
    }

    @Test
    fun parsesAttachedAndAdopted() {
        val attached = status("""{"pid": 100, "attachment": "attached", "attached": true, "adopted": false}""")
        assertTrue(attached.attached)
        assertEquals("llama-server PID 100 · attached", llamaAttachmentLabel(attached))

        val adopted = status("""{"pid": 200, "attachment": "adopted", "attached": false, "adopted": true}""")
        assertTrue(adopted.adopted)
        assertEquals("llama-server PID 200 · adopted", llamaAttachmentLabel(adopted))
    }

    @Test
    fun missingOrNullFieldsStayUnknown() {
        val stopped = status("""{"running": false, "pid": null, "attachment": null}""")
        assertNull(stopped.pid)
        assertNull(stopped.attachment)
        assertNull(llamaAttachmentLabel(stopped))

        // Older daemon without the new fields.
        val legacy = status("""{"running": true, "healthy": true}""")
        assertNull(legacy.pid)
        assertNull(legacy.attachment)
        assertNull(llamaAttachmentLabel(legacy))
    }

    @Test
    fun fallsBackToBooleanFlagsAndPidOnly() {
        assertEquals(
            "llama-server PID 7 · adopted",
            llamaAttachmentLabel(LlamaServerStatus(pid = 7, adopted = true)),
        )
        assertEquals(
            "llama-server PID 8 · attached",
            llamaAttachmentLabel(LlamaServerStatus(pid = 8, attachment = "Attached")),
        )
        assertEquals("llama-server PID 9", llamaAttachmentLabel(LlamaServerStatus(pid = 9, attachment = "weird")))
        assertNull(llamaAttachmentLabel(LlamaServerStatus(pid = 0, attachment = "owned")))
    }

    @Test
    fun parsesPidGivenAsString() {
        val llama = status("""{"pid": "321", "attachment": "owned"}""")
        assertEquals(321, llama.pid)
    }
}
