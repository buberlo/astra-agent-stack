package com.buberlo.astraagent

import com.buberlo.astraagent.data.AstraJsonParser
import com.buberlo.astraagent.data.taskPayload
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MemoryTest {
    @Test fun parseMemoryListAndSaveResponse() {
        val item = JSONObject(
            """{"id":"abc","category":"preference","content":"Tea","tags":"drink, green",
                "created_at":"2026-01-01T12:30:00Z","updated_at":"2026-01-02T03:04:05Z","deduplicated":true}""",
        )
        val page = AstraJsonParser.parseMemories(JSONObject("""{"items":[$item],"total":17}"""))
        assertEquals(17, page.total)
        val memory = page.items.single()
        assertEquals(AstraJsonParser.parseMemory(item), memory)
        assertEquals("abc", memory.id)
        assertEquals("Tea", memory.content)
        assertEquals("drink, green", memory.tags)
        assertEquals("preference", memory.category)
        assertEquals("2026-01-02T03:04:05Z", memory.updatedAt)
        assertTrue(AstraJsonParser.parseMemories(JSONObject("""{"items":[],"total":0}""")).items.isEmpty())
    }

    @Test fun taskPayloadAndHistoryPreserveMode() {
        assertEquals(false, taskPayload("Hello").get("incognito"))
        val payload = taskPayload("Hello", "New chat", true)
        assertEquals(true, payload.get("incognito"))
        assertEquals("Hello", payload.getString("prompt"))
        assertEquals("New chat", payload.getString("title"))
        assertTrue(AstraJsonParser.parseTaskDetail(payload).incognito)
        assertFalse(AstraJsonParser.parseTaskDetail(JSONObject()).incognito)
    }
}
