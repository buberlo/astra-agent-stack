package com.buberlo.astraagent.voice

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

data class VoiceDownloadProgress(val bytesDownloaded: Long, val totalBytes: Long, val currentFile: String)

interface VoiceModelStore {
    fun isInstalled(): Boolean
    suspend fun downloadModel(onProgress: (VoiceDownloadProgress) -> Unit)
    fun deleteModel()
}

class VoiceModelManager(
    baseDir: File,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build(),
    private val files: List<VoiceModelFile> = ParakeetV3ModelSpec.files,
    directoryName: String = ParakeetV3ModelSpec.directoryName,
) : VoiceModelStore {
    val modelDir = baseDir.resolve("voice-models/$directoryName")

    override fun isInstalled() = files.all {
        val file = modelDir.resolve(it.name)
        file.isFile && file.length() == it.size
    }

    override fun deleteModel() {
        if (!modelDir.deleteRecursively()) throw IOException("Could not remove the voice model.")
    }

    override suspend fun downloadModel(onProgress: (VoiceDownloadProgress) -> Unit) = withContext(Dispatchers.IO) {
        modelDir.mkdirs()
        val total = files.sumOf { it.size }
        var completed = 0L
        for (spec in files) {
            ensureActive()
            val target = modelDir.resolve(spec.name)
            val part = modelDir.resolve("${spec.name}.part")
            fun report(bytes: Long) = onProgress(VoiceDownloadProgress(completed + bytes, total, spec.name))
            if (!target.isFile || target.length() != spec.size) {
                if (part.length() > spec.size) Files.delete(part.toPath())
                report(part.length())
                if (part.length() < spec.size && !fetch(spec, part, part.length(), ::report)) {
                    fetch(spec, part, 0, ::report)
                }
                if (part.length() != spec.size || checksum(part) != spec.sha256) {
                    part.delete()
                    throw IOException("Verification failed for ${spec.name}. Please retry.")
                }
                ensureActive()
                Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            }
            report(spec.size)
            completed += spec.size
        }
    }

    private suspend fun checksum(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    // Return false for a rejected or malformed range so the caller retries without Range.
    private suspend fun fetch(spec: VoiceModelFile, part: File, offset: Long, report: (Long) -> Unit): Boolean =
        coroutineScope {
            val request = Request.Builder().url(spec.url).header("Accept-Encoding", "identity")
            if (offset > 0) request.header("Range", "bytes=$offset-")
            val call = client.newCall(request.build())
            // Await separately so cancellation interrupts even a blocked socket read.
            val transfer = async(Dispatchers.IO) {
                call.execute().use { response ->
                    val expected = "bytes $offset-${spec.size - 1}/${spec.size}"
                    val invalidRange = response.code == 206 && response.header("Content-Range") != expected
                    if (offset > 0 && (response.code == 416 || invalidRange)) return@use false
                    val append = offset > 0 && response.code == 206
                    if (!append && response.code != 200) throw IOException("Download failed (HTTP ${response.code}).")
                    var bytes = if (append) offset else 0L
                    val input = response.body?.byteStream()
                        ?: throw IOException("Empty response body for ${spec.name}.")
                    FileOutputStream(part, append).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            bytes += count
                            if (bytes > spec.size) {
                                part.delete()
                                throw IOException("Unexpected size for ${spec.name}.")
                            }
                            output.write(buffer, 0, count)
                            if (bytes == spec.size || bytes / 262_144 != (bytes - count) / 262_144) report(bytes)
                        }
                    }
                    true
                }
            }
            try {
                transfer.await()
            } finally {
                call.cancel()
            }
        }
}
