package com.buberlo.astraagent.voice

import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VoiceModelManagerTest {
    @get:Rule val folder = TemporaryFolder()
    private val payload = "verified model"
    private val hash = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray()).joinToString("") { "%02x".format(it) }
    private val requests = CopyOnWriteArrayList<String>()
    private lateinit var manager: VoiceModelManager
    private val part get() = manager.modelDir.resolve("model.part")
    private val target get() = manager.modelDir.resolve("model")
    @Volatile private var mode = "normal"

    @Before fun setup() {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val response = Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("Stub")
            val range = chain.request().header("Range")
            requests += range ?: "full"
            if (range != null && mode == "unsatisfiable") {
                return@addInterceptor response.code(416).body("".toResponseBody()).build()
            }
            val partial = range != null && mode != "ignore"
            if (partial) {
                val start = if (mode == "invalid") 2 else 3
                response.header("Content-Range", "bytes $start-13/14")
            }
            val content = when {
                mode == "corrupt" -> payload.uppercase()
                mode == "short" -> payload.dropLast(1)
                mode == "oversized" -> payload + "!"
                partial -> payload.drop(3)
                else -> payload
            }.toByteArray()
            response.code(if (partial) 206 else 200).body(content.toResponseBody()).build()
        }.build()
        val spec = VoiceModelFile("model", payload.length.toLong(), hash, "https://example.test/model")
        manager = VoiceModelManager(folder.root, client, listOf(spec))
        manager.modelDir.mkdirs()
    }

    @Test fun installationAndDeletion() = runBlocking {
        assertFalse(manager.isInstalled())
        val progress = mutableListOf<VoiceDownloadProgress>()
        manager.downloadModel { progress += it }
        assertEquals(VoiceDownloadProgress(14, 14, "model"), progress.last())
        assertTrue(manager.isInstalled())
        assertEquals(payload, target.readText())
        assertFalse(part.exists())
        manager.downloadModel {}
        assertEquals(listOf("full"), requests)
        target.writeText("bad")
        assertFalse(manager.isInstalled())
        part.writeText("old")
        manager.deleteModel()
        assertFalse(part.exists())
        assertFalse(target.exists())
    }

    @Test fun rejectsBadHashAndSize() = runBlocking {
        for (response in listOf("corrupt", "short")) {
            mode = response
            val failure = runCatching { manager.downloadModel {} }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertFalse(manager.isInstalled())
            assertFalse(part.exists())
        }
    }

    @Test fun cancelledTransferKeepsUnpublishedDataForRetry() = runBlocking {
        val job = launch {
            manager.downloadModel { if (it.bytesDownloaded > 0) cancel() }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertFalse(target.exists())
        assertEquals(payload, part.readText())
        manager.downloadModel {}
        assertTrue(manager.isInstalled())
        assertEquals(listOf("full"), requests)
    }

    @Test fun resumesAndVerifiesEntireFile() = runBlocking {
        part.writeText("ver")
        manager.downloadModel {}
        assertEquals(listOf("bytes=3-"), requests)
        assertEquals(payload, target.readText())
        target.delete()
        part.writeText("bad")
        assertTrue(runCatching { manager.downloadModel {} }.exceptionOrNull() is IOException)
        assertFalse(part.exists())
    }

    @Test fun retriesWithoutRangeAfter416() = runBlocking {
        mode = "unsatisfiable"
        part.writeText("bad")
        manager.downloadModel {}
        assertEquals(listOf("bytes=3-", "full"), requests)
        assertEquals(payload, target.readText())
        assertFalse(part.exists())
    }

    @Test fun rejectsOversizedResponseDuringTransfer() = runBlocking {
        mode = "oversized"
        val failure = runCatching { manager.downloadModel {} }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals("Unexpected size for model.", failure?.message)
        assertFalse(part.exists())
        assertFalse(target.exists())
    }

    @Test fun handlesIgnoredAndInvalidRanges() = runBlocking {
        for (response in listOf("ignore", "invalid")) {
            mode = response
            part.writeText("bad")
            manager.downloadModel {}
            assertEquals(payload, target.readText())
            target.delete()
        }
        assertEquals(listOf("bytes=3-", "bytes=3-", "full"), requests)
    }
}
