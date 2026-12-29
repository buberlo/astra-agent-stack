package com.buberlo.astraagent

import com.buberlo.astraagent.data.AstraJsonParser
import com.buberlo.astraagent.data.InferenceOffloadSettings
import com.buberlo.astraagent.data.LlamaCapabilities
import com.buberlo.astraagent.ui.modelDisplayLabel
import com.buberlo.astraagent.ui.modelOffloadBadge
import com.buberlo.astraagent.ui.shardProgressLabel
import com.buberlo.astraagent.viewmodel.loadError
import com.buberlo.astraagent.viewmodel.mergeStatusModels
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class Qwen4OffloadTest {
    private val caps = """{"supports_moe_cache_fit":true,"supports_moe_cache_host_mib":true,
        "supports_lazy_mode":true,"supports_load_mode":true,"supports_ple":true,
        "supports_qwen4":true,"probed":true,"source":"help"}"""

    private fun catalog() = JSONObject("""
        {"models":[{"id":"qwen4","installed":false,"shard_count":2,"shards_present":1,"complete":false}],
         "catalog_info":{"qwen4":{"url":"first","label":"Qwen4-35B-A3B","sha256":null,
             "ram_hint":"12 GB RAM","quant":"Q4_K_M","tags":["moe","ssd"],"offload_profile":"qwen4_ssd_moe",
             "files":[{"url":"first","sha256":"${"a".repeat(64)}","size_bytes":6000000000,"role":"shard"},
                      {"url":"second","sha256":"${"b".repeat(64)}","size_bytes":5000000000,"role":"shard"}]}},
         "llama_capabilities":$caps,"models_dir_free_bytes":31000000000}
    """)

    @Test fun activeServerAndCapabilities() {
        val server = AstraJsonParser.parseStatus(JSONObject("""
            {"llama_server":{"capabilities":$caps,"ssd_offload_active":true,"ssd_offload_mode":"on",
                "moe_cache_fit":false,"lazy_mode":false,"moe_cache_host_mib":4096,"ple_path":"/data/ple"}}
        """)).llamaServer
        assertTrue(server.ssdOffloadActive)
        assertEquals("on", server.ssdOffloadMode)
        assertFalse(server.moeCacheFit)
        assertFalse(server.lazyMode)
        assertEquals(4096, server.moeCacheHostMib)
        assertEquals("/data/ple", server.plePath)
        assertEquals(LlamaCapabilities(true, true, true, true, true, true, true, "help"), server.capabilities)
    }

    @Test fun legacyDefaults() {
        val server = AstraJsonParser.parseStatus(JSONObject("""{"llama_server":{"running":true}}""")).llamaServer
        assertEquals(LlamaCapabilities(), server.capabilities)
        assertFalse(server.ssdOffloadActive)
        assertEquals("auto", server.ssdOffloadMode)
        assertTrue(server.moeCacheFit && server.lazyMode)
        assertNull(server.moeCacheHostMib)
        assertNull(server.plePath)
        val result = AstraJsonParser.parseModels(JSONObject("""{"models":[{"id":"old","installed":true}]}"""))
        assertNull(result.modelsDirFreeBytes)
        assertNull(result.llamaCapabilities)
        with(result.models.single()) {
            assertEquals(1, shardCount)
            assertEquals(1, shardsPresent)
            assertTrue(complete)
            assertNull(loadError(server.capabilities))
        }
    }

    @Test fun partialCatalogAndLoadGuards() {
        val result = AstraJsonParser.parseModels(catalog())
        assertEquals(31000000000L, result.modelsDirFreeBytes)
        val model = result.models.single()
        assertEquals("Qwen4-35B-A3B", model.displayName)
        assertEquals("qwen4_ssd_moe", model.offloadProfile)
        assertEquals("Q4_K_M", model.quant)
        assertEquals("12 GB RAM", model.ramHint)
        assertEquals(listOf("moe", "ssd"), model.tags)
        assertEquals(11000000000L, model.sizeBytes)
        assertEquals(2, model.files.size)
        assertEquals("second", model.files.last().url)
        assertEquals("shard", model.files.last().role)
        assertTrue(model.checksumVerified)
        assertEquals(1, model.shardsPresent)
        assertFalse(model.complete)
        assertEquals("SSD/UFS Offload · 2 shards", modelOffloadBadge(model))
        val supported = requireNotNull(result.llamaCapabilities)
        assertNotNull(model.loadError(supported))
        val ready = model.copy(installed = true, complete = true, shardsPresent = 2)
        assertNotNull(ready.loadError(LlamaCapabilities(probed = true)))
        assertNull(ready.loadError(supported))
    }

    @Test fun catalogOnlyAndDigestCoverage() {
        val json = catalog().apply { remove("models") }
        val entry = json.getJSONObject("catalog_info").getJSONObject("qwen4")
        entry.getJSONArray("files").getJSONObject(1).put("sha256", JSONObject.NULL)
        fun model() = AstraJsonParser.parseModels(json).models.single()
        assertFalse(model().checksumVerified)
        assertEquals(2, model().shardCount)
        entry.put("sha256", "d".repeat(64))
        assertFalse(model().checksumVerified)
        val second = entry.getJSONArray("files").getJSONObject(1)
        for (invalid in listOf("", " ", "b".repeat(63), "g".repeat(64))) {
            second.put("sha256", invalid)
            assertFalse(model().checksumPinned)
        }
        second.put("sha256", "B".repeat(64))
        assertTrue(model().checksumVerified)
    }

    @Test fun freshAndInterruptedDownloads() {
        val json = catalog()
        val row = json.getJSONArray("models").getJSONObject(0)
        fun model() = AstraJsonParser.parseModels(json).models.single()
        row.put("shards_present", 0).put("partial", false)
        assertFalse(model().complete)
        assertFalse(model().isIncompleteDownload)
        assertNull(model().loadError(LlamaCapabilities()))
        row.put("partial", true)
        assertTrue(model().isIncompleteDownload)
        row.put("partial", false).put("partial_bytes", 5000000000L)
        assertEquals(5000000000L, model().partialBytes)
        assertTrue(model().isIncompleteDownload)
        row.remove("partial_bytes")
        row.put("shards_present", 1)
        assertTrue(model().isIncompleteDownload)
        assertFalse(model().copy(installed = true).isIncompleteDownload)
        val legacy = AstraJsonParser.parseModels(JSONObject("""{"models":[{"id":"new"}]}""")).models.single()
        assertFalse(legacy.isIncompleteDownload)
        assertEquals(0, legacy.shardsPresent)
    }

    @Test fun capabilityChecksDependOnProbeModeAndProfile() {
        val ready = AstraJsonParser.parseModels(catalog()).models.single()
            .copy(installed = true, complete = true, shardsPresent = 2)
        val unsupported = LlamaCapabilities(probed = true)
        assertNull(ready.loadError(unsupported, "off"))
        assertNull(ready.loadError(LlamaCapabilities(), "auto"))
        assertNull(ready.loadError(LlamaCapabilities(), "on"))
        assertNotNull(ready.loadError(unsupported, "auto"))
        val generic = ready.copy(offloadProfile = null)
        assertNull(generic.loadError(unsupported, "auto"))
        assertNotNull(generic.loadError(unsupported, "on"))
        assertTrue(generic.copy(path = "/models/Qwen4-35B-A3B-Q4.gguf").isQwen4Offload)
        assertTrue(generic.copy(id = "qwen4-35b-a3b").isQwen4Offload)
    }

    @Test fun hostCacheRequiresFit() {
        val settings = InferenceOffloadSettings(moeCacheFit = false)
        assertTrue(settings.hostCacheValid)
        assertFalse(settings.copy(moeCacheHostMib = 1024).hostCacheValid)
        assertTrue(settings.copy(moeCacheFit = true, moeCacheHostMib = 1024).hostCacheValid)
    }

    @Test fun sparseStatusPreservesMetadataAndPartialState() {
        val existing = AstraJsonParser.parseModels(catalog()).models
        fun merge(row: String) = mergeStatusModels(existing,
            AstraJsonParser.parseStatus(JSONObject("""{"models":[$row]}""")).models).single()
        val partial = merge("""{"id":"qwen4"}""")
        assertFalse(partial.complete)
        val countOnly = merge("""{"id":"qwen4","shard_count":2}""")
        assertFalse(countOnly.complete)
        assertEquals(1, countOnly.shardsPresent)
        val completionOnly = merge("""{"id":"qwen4","installed":true,"complete":true}""")
        assertEquals(2, completionOnly.shardsPresent)
        assertEquals(2, completionOnly.shardCount)
        assertEquals(existing.single().files, partial.files)
        assertEquals(2, partial.shardCount)
        assertEquals("qwen4_ssd_moe", partial.offloadProfile)
        assertFalse(merge("""{"id":"qwen4","url":"other"}""").checksumPinned)
        assertTrue(merge("""{"id":"qwen4","complete":true,"shard_count":2,"shards_present":2}""").complete)
    }

    @Test fun displayAndProgress() {
        assertEquals("Qwen4-35B-A3B-Q4_K_M", modelDisplayLabel("/models/Qwen4-35B-A3B-Q4_K_M-00001-of-00002.gguf"))
        assertEquals("Shard 1/2 · 42%", shardProgressLabel("qwen4: Shard 1/2 · 42% (2 GB)"))
        assertNull(shardProgressLabel("Verifying checksum"))
    }

    @Test fun settingsRoundTripAndExplicitAutoReset() {
        val defaults = AstraJsonParser.parseSettings(JSONObject())
        assertEquals(InferenceOffloadSettings(), defaults)
        assertEquals("auto", defaults.toJson().getString("ssd_offload_mode"))
        assertSame(JSONObject.NULL, defaults.toJson().get("moe_cache_host_mib"))
        assertSame(JSONObject.NULL, defaults.toJson().get("ple_path"))
        val custom = InferenceOffloadSettings("off", true, false, 2048, "/data/ple")
        assertEquals(custom, AstraJsonParser.parseSettings(custom.toJson()))
    }
}
