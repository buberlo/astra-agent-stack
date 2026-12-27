package com.buberlo.astraagent.data

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

sealed interface UpdateCheckResult {
    data class Ok(val release: AppUpdateLogic.LatestRelease) : UpdateCheckResult

    data class Failed(val message: String) : UpdateCheckResult
}

sealed interface UpdateDownloadResult {
    data class Ready(val apkFile: File) : UpdateDownloadResult

    data class Failed(val message: String) : UpdateDownloadResult
}

/**
 * Queries GitHub Releases for the latest Astra Agent APK, downloads it into the
 * app cache (cache/apks, exposed through the existing FileProvider paths) and
 * verifies it before the installer is launched.
 */
class AppUpdater(private val context: Context) {
    private val httpClient =
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

    suspend fun checkLatest(): UpdateCheckResult =
        withContext(Dispatchers.IO) {
            try {
                val req =
                    Request.Builder()
                        .url(AppUpdateLogic.LATEST_RELEASE_URL)
                        .header("Accept", "application/vnd.github+json")
                        .header("User-Agent", "AstraAgent")
                        .get()
                        .build()
                httpClient.newCall(req).execute().use { resp ->
                    when {
                        resp.code == 404 ->
                            return@withContext UpdateCheckResult.Failed("No published release found on GitHub.")
                        resp.code == 403 || resp.code == 429 ->
                            return@withContext UpdateCheckResult.Failed(
                                "GitHub rate limit reached (HTTP ${resp.code}). Please try again later.",
                            )
                        !resp.isSuccessful ->
                            return@withContext UpdateCheckResult.Failed("GitHub returned HTTP ${resp.code}.")
                    }
                    val text = resp.body?.string().orEmpty()
                    val release = AppUpdateLogic.parseLatestRelease(JSONObject(text))
                    if (release.tagName.isBlank()) {
                        UpdateCheckResult.Failed("Unexpected release response from GitHub.")
                    } else {
                        UpdateCheckResult.Ok(release)
                    }
                }
            } catch (e: IOException) {
                UpdateCheckResult.Failed("Network error: ${e.message ?: e.javaClass.simpleName}. Check the internet connection.")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                UpdateCheckResult.Failed("Could not read release info: ${e.message ?: e.javaClass.simpleName}")
            }
        }

    /**
     * Downloads [asset] to cache/apks, reporting (downloadedBytes, totalBytes).
     * The result is verified: it must be this app's package, match [versionName],
     * be newer than the installed app and be signed with the Astra stable signing key.
     */
    suspend fun download(
        asset: AppUpdateLogic.ReleaseAsset,
        versionName: String,
        onProgress: (downloaded: Long, total: Long) -> Unit,
    ): UpdateDownloadResult =
        withContext(Dispatchers.IO) {
            val apksDir = File(context.cacheDir, "apks").apply { mkdirs() }
            val safeVersion = versionName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "latest" }
            val destFile = File(apksDir, "astra-agent-$safeVersion.apk")
            // Unique per attempt so a cancelled download that is still unwinding cannot
            // truncate or delete the partial file of an immediate retry.
            val tmpFile = File(apksDir, "astra-agent-$safeVersion-${UUID.randomUUID()}.apk.part")
            try {
                // Remove stale completed update APKs and abandoned partial files (older than 1 hour,
                // so a concurrent attempt is never touched).
                val staleBefore = System.currentTimeMillis() - 60 * 60 * 1000L
                apksDir.listFiles()?.forEach { f ->
                    if (!f.name.startsWith("astra-agent-") || f == destFile) return@forEach
                    if (f.name.endsWith(".apk") || f.lastModified() < staleBefore) f.delete()
                }
                val req =
                    Request.Builder()
                        .url(asset.downloadUrl)
                        .header("User-Agent", "AstraAgent")
                        .get()
                        .build()
                val call = httpClient.newCall(req)
                // Make coroutine cancellation abort the blocking HTTP request/read immediately.
                val cancelHandle =
                    coroutineContext.job.invokeOnCompletion { cause ->
                        if (cause is CancellationException) call.cancel()
                    }
                try {
                    call.execute().use { resp ->
                        if (!resp.isSuccessful) {
                            return@withContext UpdateDownloadResult.Failed("Download failed (HTTP ${resp.code}).")
                        }
                        val body = resp.body ?: return@withContext UpdateDownloadResult.Failed("Empty download response.")
                        val total = body.contentLength().takeIf { it > 0L } ?: asset.sizeBytes
                        body.byteStream().use { input ->
                            tmpFile.outputStream().use { output ->
                                val buffer = ByteArray(32 * 1024)
                                var downloaded = 0L
                                var lastReport = 0L
                                onProgress(0L, total)
                                while (true) {
                                    coroutineContext.ensureActive()
                                    val read = input.read(buffer)
                                    if (read == -1) break
                                    output.write(buffer, 0, read)
                                    downloaded += read
                                    if (downloaded - lastReport >= 256 * 1024) {
                                        lastReport = downloaded
                                        onProgress(downloaded, total)
                                    }
                                }
                                onProgress(downloaded, total)
                                if (asset.sizeBytes > 0L && downloaded != asset.sizeBytes) {
                                    return@withContext UpdateDownloadResult.Failed(
                                        "Download incomplete (${AppUpdateLogic.formatBytes(downloaded)} of " +
                                            "${AppUpdateLogic.formatBytes(asset.sizeBytes)}).",
                                    )
                                }
                            }
                        }
                    }
                } finally {
                    cancelHandle.dispose()
                }
                coroutineContext.ensureActive()
                if (destFile.exists()) destFile.delete()
                if (!tmpFile.renameTo(destFile)) {
                    tmpFile.copyTo(destFile, overwrite = true)
                }
                val problem = verifyApk(destFile, versionName)
                if (problem != null) {
                    destFile.delete()
                    return@withContext UpdateDownloadResult.Failed(problem)
                }
                UpdateDownloadResult.Ready(destFile)
            } catch (e: IOException) {
                coroutineContext.ensureActive()
                UpdateDownloadResult.Failed("Download failed: ${e.message ?: e.javaClass.simpleName}")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                UpdateDownloadResult.Failed("Download failed: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                // Covers failures, size mismatches, cancellation and early returns.
                tmpFile.delete()
            }
        }

    /**
     * Returns null if the APK is valid for an in-place update to [expectedVersionName],
     * otherwise an error message.
     */
    @Suppress("DEPRECATION")
    fun verifyApk(apkFile: File, expectedVersionName: String): String? {
        val pm = context.packageManager
        val info =
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageArchiveInfo(
                        apkFile.absolutePath,
                        PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
                    )
                } else {
                    pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
                }
            } catch (e: Exception) {
                null
            } ?: return "Downloaded file is not a valid APK."

        if (info.packageName != context.packageName) {
            return "Downloaded APK is for ${info.packageName}, not ${context.packageName}."
        }
        if (AppUpdateLogic.compareVersions(info.versionName, expectedVersionName) != 0) {
            return "Downloaded APK is version ${info.versionName ?: "?"}, but release $expectedVersionName was expected."
        }
        val installed =
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
                } else {
                    pm.getPackageInfo(context.packageName, 0)
                }
            }.getOrNull()
        if (installed != null && info.longVersionCode <= installed.longVersionCode) {
            return "Downloaded APK (version code ${info.longVersionCode}) is not newer than the installed app " +
                "(version code ${installed.longVersionCode})."
        }
        val signers = info.signingInfo?.apkContentsSigners.orEmpty()
        if (signers.isEmpty()) {
            return "Could not read the signer certificate of the downloaded APK."
        }
        val digests =
            signers.map { sig ->
                MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
                    .joinToString("") { b -> "%02x".format(b) }
            }
        if (digests.none { it == AppUpdateLogic.STABLE_SIGNER_SHA256 }) {
            return "Downloaded APK is not signed with the Astra stable signing key; refusing to install."
        }
        return null
    }
}
