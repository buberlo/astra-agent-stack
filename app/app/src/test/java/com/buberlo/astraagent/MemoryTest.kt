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

    @Test fun workspaceIndexStatus() {
        val json = JSONObject("""{"enabled":true,"state":"indexing","files":2,"chunks":7,
            "embedded_chunks":3,"last_indexed":null,"error":null}""")
        val busy = AstraJsonParser.parseWorkspaceIndex(json)
        assertTrue(busy.enabled)
        assertEquals(3, busy.embedded)
        assertNull(busy.lastIndexed)
        assertNull(busy.error)
        val ready = AstraJsonParser.parseWorkspaceIndex(json.put("state", "idle").put("last_indexed", 1800000000L))
        assertEquals(1800000000L, ready.lastIndexed)
        assertEquals("idle", ready.state)
    }

    @Test fun semanticMemoryStatus() {
        assertFalse(AstraJsonParser.parseMemories(JSONObject("""{"items":[],"total":0}""")).semantic)
        assertTrue(AstraJsonParser.parseMemories(JSONObject("""{"items":[],"total":0,"semantic":true}""")).semantic)
        val json = JSONObject("""{"state":"off","enabled":false,"installed":false,"model":"multilingual-e5-small",
            "size_bytes":132439008,"downloaded_bytes":0,"indexed":0,"total":3,"error":null}""")
        val off = AstraJsonParser.parseSemanticMemory(json)
        assertNull(off.error)
        assertFalse(off.busy)
        assertEquals("Off · downloads multilingual-e5-small (132 MB)", off.label)
        val loading = AstraJsonParser.parseSemanticMemory(
            json.put("state", "downloading").put("downloaded_bytes", 66219504L))
        assertTrue(loading.busy)
        assertEquals("Downloading embedding model · 50 %", loading.label)
        val failed = AstraJsonParser.parseSemanticMemory(
            json.put("state", "ready").put("enabled", true).put("installed", true).put("error", "timeout"))
        assertEquals("Keyword search only for now: timeout", failed.label)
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
