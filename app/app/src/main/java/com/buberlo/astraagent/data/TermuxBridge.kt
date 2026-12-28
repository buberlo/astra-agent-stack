package com.buberlo.astraagent.data

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

enum class TermuxAppTarget(
    val packageName: String,
    val displayName: String,
    val githubRepo: String,
    val fallbackFileName: String,
) {
    TERMUX(
        packageName = "com.termux",
        displayName = "Termux",
        githubRepo = "termux/termux-app",
        fallbackFileName = "termux-arm64.apk",
    ),
    TERMUX_API(
        packageName = "com.termux.api",
        displayName = "Termux:API",
        githubRepo = "termux/termux-api",
        fallbackFileName = "termux-api.apk",
    ),
}

enum class TermuxAction(val label: String) {
    BOOTSTRAP_STACK("Install / Bootstrap Stack"),
    START_DAEMON("Start / Restart Daemon"),
    BUILD_LLAMA("Build / Update llama-server"),
}

data class TermuxPackageStatus(
    val termuxInstalled: Boolean = false,
    val termuxApiInstalled: Boolean = false,
    val runCommandPermissionGranted: Boolean = false,
    val canInstallPackages: Boolean = false,
)

data class ReleaseApkAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
)

sealed interface ApkInstallResult {
    data class InstallerLaunched(val apkFile: File, val assetName: String) : ApkInstallResult

    data class NeedsInstallPermission(val apkFile: File, val assetName: String) : ApkInstallResult

    data class Failed(val message: String) : ApkInstallResult
}

sealed interface TermuxCommandResult {
    data class Launched(val action: TermuxAction) : TermuxCommandResult

    data object TermuxNotInstalled : TermuxCommandResult

    data object PermissionRequired : TermuxCommandResult

    data class FallbackToClipboard(
        val action: TermuxAction,
        val command: String,
        val reason: String,
    ) : TermuxCommandResult
}

/**
 * Pure-Kotlin helpers for Termux commands and GitHub Release / F-Droid APK selection.
 * Kept Android-free so JVM unit tests can exercise all command and asset logic directly.
 */
object TermuxCommandHelper {
    const val PERMISSION_RUN_COMMAND = "com.termux.permission.RUN_COMMAND"
    const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"
    const val TERMUX_PACKAGE = "com.termux"
    const val TERMUX_API_PACKAGE = "com.termux.api"
    const val TERMUX_RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
    const val TERMUX_BASH_PATH = "/data/data/com.termux/files/usr/bin/bash"
    const val TERMUX_HOME_DIR = "/data/data/com.termux/files/home"

    const val EXTRA_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
    const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
    const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
    const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"

    const val ENABLE_EXTERNAL_APPS_COMMAND =
        "mkdir -p ~/.termux && echo allow-external-apps=true >> ~/.termux/termux.properties && termux-reload-settings"

    const val REPO_URL = "https://github.com/buberlo/astra-agent-stack.git"

    fun buildCommand(action: TermuxAction): String =
        when (action) {
            TermuxAction.BOOTSTRAP_STACK -> buildBootstrapCommand()
            TermuxAction.START_DAEMON -> buildStartDaemonCommand()
            TermuxAction.BUILD_LLAMA -> buildLlamaBuildCommand()
        }

    /**
     * Resolves the stack sources. The ADB provisioner installs them into
     * ~/.astra-agent-stack/repo (a plain copy, not a git checkout); the in-Termux
     * bootstrap clones into ~/astra-agent-stack. Prefer whichever exists.
     */
    private const val RESOLVE_REPO =
        "if [ -f \"\$HOME/.astra-agent-stack/repo/termux/bootstrap.sh\" ]; then " +
            "ASTRA_REPO=\"\$HOME/.astra-agent-stack/repo\"; " +
            "else ASTRA_REPO=\"\$HOME/astra-agent-stack\"; fi; "

    fun buildBootstrapCommand(): String =
        "command -v git >/dev/null 2>&1 || pkg install -y git; " +
            RESOLVE_REPO +
            "if [ -d \"\$ASTRA_REPO/.git\" ]; then " +
            "git -C \"\$ASTRA_REPO\" pull --ff-only; " +
            "elif [ ! -f \"\$ASTRA_REPO/termux/bootstrap.sh\" ]; then " +
            "git clone $REPO_URL \"\$ASTRA_REPO\"; fi && " +
            "bash \"\$ASTRA_REPO/termux/bootstrap.sh\""

    /** Recheck inside Termux before replacing a hung session. Even HTTP 401 means it is alive. */
    fun buildRecoveryCommand(): String =
        "port=8765; config=\"\$HOME/.astra-agent-stack/config/daemon.json\"; " +
            "if [ -f \"\$config\" ]; then port=\$(jq -er '.port // 8765' \"\$config\") || exit 1; fi; " +
            "[[ \$port =~ ^[0-9]+\$ ]] || exit 1; " +
            "command -v curl >/dev/null || exit 1; " +
            "curl -s --noproxy '*' --max-time 5 \"http://127.0.0.1:\$port/api/health\" >/dev/null || { " +
            buildStartDaemonCommand() + "; }"

    fun buildStartDaemonCommand(): String =
        "mkdir -p \"\$HOME/.astra-agent-stack/logs\" \"\$HOME/.astra-agent-stack/state\"; " +
            "ASTRA_DAEMON_DIR=\"\"; " +
            "for candidate in \"\$HOME/.astra-agent-stack/repo/daemon\" \"\$HOME/astra-agent-stack/daemon\"; do " +
            "if [ -f \"\$candidate/astra_daemon/__main__.py\" ]; then ASTRA_DAEMON_DIR=\"\$candidate\"; break; fi; " +
            "done; " +
            // Do not kill a healthy daemon when no daemon sources can be found.
            // Skip the restart instead of calling exit, so pasting the clipboard
            // fallback into an interactive Termux shell does not close that shell.
            "if [ -z \"\$ASTRA_DAEMON_DIR\" ]; then " +
            "echo \"Astra daemon sources not found in ~/.astra-agent-stack/repo or ~/astra-agent-stack; daemon left unchanged\" " +
            "| tee -a \"\$HOME/.astra-agent-stack/logs/daemon.log\"; " +
            "else " +
            "tmux kill-session -t astra-daemon 2>/dev/null || true; " +
            "(termux-wake-lock && touch \"\$HOME/.astra-agent-stack/state/wakelock.active\") || true; " +
            "tmux new-session -d -s astra-daemon " +
            "\"export ASTRA_HOME=\\\"\$HOME/.astra-agent-stack\\\" PYTHONPATH=\\\"\$ASTRA_DAEMON_DIR\\\"; " +
            "exec python -m astra_daemon >>\\\"\$HOME/.astra-agent-stack/logs/daemon.log\\\" 2>&1\"; " +
            "fi"

    fun buildLlamaBuildCommand(): String =
        RESOLVE_REPO +
            "bash \"\$ASTRA_REPO/termux/install-llama.sh\""

    fun githubLatestReleaseUrl(repo: String): String =
        "https://api.github.com/repos/$repo/releases/latest"

    fun fdroidPackageApiUrl(packageName: String): String =
        "https://f-droid.org/api/v1/packages/$packageName"

    fun selectReleaseApkAsset(releaseJson: JSONObject): ReleaseApkAsset? {
        val assets = releaseJson.optJSONArray("assets") ?: return null
        val candidates = mutableListOf<ReleaseApkAsset>()
        for (i in 0 until assets.length()) {
            val item = assets.optJSONObject(i) ?: continue
            val name = item.optString("name", "")
            val url = item.optString("browser_download_url", "")
            if (name.endsWith(".apk", ignoreCase = true) && url.startsWith("https://")) {
                candidates.add(
                    ReleaseApkAsset(
                        name = name,
                        downloadUrl = url,
                        sizeBytes = item.optLong("size", 0L),
                    ),
                )
            }
        }
        if (candidates.isEmpty()) return null

        // Prioritize F-Droid/ARM64 builds (avoiding x86/armeabi-v7a) for Snapdragon 8 Elite (SM8750).
        return candidates.maxByOrNull { assetScore(it.name.lowercase()) }
    }

    fun parseFdroidFallbackApk(packageName: String, fdroidJson: JSONObject): ReleaseApkAsset? {
        val suggested = fdroidJson.optLong("suggestedVersionCode", -1L)
        if (suggested <= 0L) return null
        val name = "${packageName}_$suggested.apk"
        return ReleaseApkAsset(
            name = name,
            downloadUrl = "https://f-droid.org/repo/$name",
            sizeBytes = 0L,
        )
    }

    private fun assetScore(lowerName: String): Int {
        var score = 0
        if (lowerName.contains("arm64-v8a") || lowerName.contains("arm64")) score += 100
        if (lowerName.contains("universal")) score += 50
        if (lowerName.contains("fdroid")) score += 40
        if (lowerName.contains("github")) score += 20
        if (lowerName.contains("apt-android-7")) score += 15
        if (lowerName.contains("x86") || lowerName.contains("armeabi-v7a")) score -= 200
        if (lowerName.contains("apt-android-5")) score -= 30
        return score
    }
}

class TermuxBridge(private val context: Context) {
    private val httpClient =
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

    fun inspectPackages(): TermuxPackageStatus {
        val pm = context.packageManager
        val termuxInstalled = isPackageInstalled(pm, TermuxCommandHelper.TERMUX_PACKAGE)
        val termuxApiInstalled = isPackageInstalled(pm, TermuxCommandHelper.TERMUX_API_PACKAGE)
        val runCmdGranted =
            ContextCompat.checkSelfPermission(context, TermuxCommandHelper.PERMISSION_RUN_COMMAND) ==
                PackageManager.PERMISSION_GRANTED
        val canInstall = pm.canRequestPackageInstalls()
        return TermuxPackageStatus(
            termuxInstalled = termuxInstalled,
            termuxApiInstalled = termuxApiInstalled,
            runCommandPermissionGranted = runCmdGranted,
            canInstallPackages = canInstall,
        )
    }

    private fun isPackageInstalled(pm: PackageManager, pkg: String): Boolean =
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkg, 0)
            }
            true
        }.getOrDefault(false)

    suspend fun downloadAndInstallTermux(
        target: TermuxAppTarget,
        onProgress: (percent: Int, message: String) -> Unit,
    ): ApkInstallResult =
        withContext(Dispatchers.IO) {
            runCatching {
                onProgress(2, "Checking latest ${target.displayName} ARM64 release…")
                val asset = resolveReleaseAsset(target)
                    ?: return@withContext ApkInstallResult.Failed(
                        "Could not find an ARM64 APK for ${target.displayName}",
                    )

                val apksDir = File(context.cacheDir, "apks").apply { mkdirs() }
                val safeName = asset.name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val destFile = File(apksDir, safeName.ifBlank { target.fallbackFileName })
                val tmpFile = File(apksDir, "$safeName.part")

                onProgress(5, "Downloading ${asset.name}…")
                val req =
                    Request.Builder()
                        .url(asset.downloadUrl)
                        .header("User-Agent", "AstraAgent/1.0")
                        .get()
                        .build()

                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        error("Download failed (HTTP ${resp.code})")
                    }
                    val body = resp.body ?: error("Empty download response")
                    val total = body.contentLength().takeIf { it > 0L } ?: asset.sizeBytes
                    body.byteStream().use { input ->
                        tmpFile.outputStream().use { output ->
                            val buffer = ByteArray(16 * 1024)
                            var downloaded = 0L
                            var lastPct = 5
                            while (true) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                downloaded += read
                                if (total > 0L) {
                                    val pct = (5 + ((downloaded * 93) / total).toInt()).coerceIn(5, 98)
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        val mbDone = downloaded / (1024.0 * 1024.0)
                                        val mbTotal = total / (1024.0 * 1024.0)
                                        onProgress(pct, "%.1f / %.1f MB".format(mbDone, mbTotal))
                                    }
                                }
                            }
                        }
                    }
                }
                if (destFile.exists()) destFile.delete()
                if (!tmpFile.renameTo(destFile)) {
                    tmpFile.copyTo(destFile, overwrite = true)
                    tmpFile.delete()
                }
                onProgress(100, "Launching Android package installer…")
                launchPackageInstaller(destFile, asset.name)
            }.getOrElse { err ->
                ApkInstallResult.Failed(err.message ?: "APK download failed")
            }
        }

    fun launchPackageInstaller(apkFile: File, assetName: String = apkFile.name): ApkInstallResult {
        if (!apkFile.isFile) {
            return ApkInstallResult.Failed("Downloaded APK not found")
        }
        if (!context.packageManager.canRequestPackageInstalls()) {
            openUnknownAppSourcesSettings()
            return ApkInstallResult.NeedsInstallPermission(apkFile, assetName)
        }
        return runCatching {
            val authority = "${context.packageName}.fileprovider"
            val apkUri = FileProvider.getUriForFile(context, authority, apkFile)
            val installIntent =
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(apkUri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            context.startActivity(installIntent)
            ApkInstallResult.InstallerLaunched(apkFile, assetName)
        }.getOrElse { err ->
            ApkInstallResult.Failed(err.message ?: "Failed to launch installer")
        }
    }

    fun openUnknownAppSourcesSettings() {
        runCatching {
            val intent =
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            context.startActivity(intent)
        }
    }

    private fun resolveReleaseAsset(target: TermuxAppTarget): ReleaseApkAsset? {
        // Primary: GitHub Releases API (official termux/termux-app & termux/termux-api)
        val ghAsset =
            runCatching {
                val req =
                    Request.Builder()
                        .url(TermuxCommandHelper.githubLatestReleaseUrl(target.githubRepo))
                        .header("Accept", "application/vnd.github+json")
                        .header("User-Agent", "AstraAgent/1.0")
                        .get()
                        .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string().orEmpty()
                    TermuxCommandHelper.selectReleaseApkAsset(JSONObject(body))
                }
            }.getOrNull()
        if (ghAsset != null) return ghAsset

        // Fallback: F-Droid package API
        return runCatching {
            val req =
                Request.Builder()
                    .url(TermuxCommandHelper.fdroidPackageApiUrl(target.packageName))
                    .header("User-Agent", "AstraAgent/1.0")
                    .get()
                    .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string().orEmpty()
                TermuxCommandHelper.parseFdroidFallbackApk(target.packageName, JSONObject(body))
            }
        }.getOrNull()
    }

    companion object {
        fun startDaemon(context: Context): Boolean =
            TermuxBridge(context).runCommand(TermuxAction.START_DAEMON, automatic = true) is TermuxCommandResult.Launched
    }

    fun runCommand(action: TermuxAction): TermuxCommandResult = runCommand(action, automatic = false)

    private fun runCommand(action: TermuxAction, automatic: Boolean): TermuxCommandResult {
        val status = inspectPackages()
        if (!status.termuxInstalled) {
            return TermuxCommandResult.TermuxNotInstalled
        }
        val command = if (automatic) {
            TermuxCommandHelper.buildRecoveryCommand()
        } else {
            TermuxCommandHelper.buildCommand(action)
        }
        if (!status.runCommandPermissionGranted) {
            return TermuxCommandResult.PermissionRequired
        }
        val intent =
            Intent(TermuxCommandHelper.ACTION_RUN_COMMAND).apply {
                component =
                    ComponentName(
                        TermuxCommandHelper.TERMUX_PACKAGE,
                        TermuxCommandHelper.TERMUX_RUN_COMMAND_SERVICE,
                    )
                putExtra(TermuxCommandHelper.EXTRA_COMMAND_PATH, TermuxCommandHelper.TERMUX_BASH_PATH)
                putExtra(TermuxCommandHelper.EXTRA_ARGUMENTS, arrayOf("-lc", command))
                putExtra(TermuxCommandHelper.EXTRA_WORKDIR, TermuxCommandHelper.TERMUX_HOME_DIR)
                putExtra(TermuxCommandHelper.EXTRA_BACKGROUND, true)
            }
        return runCatching {
            checkNotNull(ContextCompat.startForegroundService(context, intent))
            TermuxCommandResult.Launched(action)
        }.getOrElse { err ->
            if (automatic) throw err
            copyToClipboard(action.label, command)
            TermuxCommandResult.FallbackToClipboard(
                action = action,
                command = command,
                reason = err.message ?: "Enable allow-external-apps=true in ~/.termux/termux.properties",
            )
        }
    }

    fun copyToClipboard(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    fun openTermux(): Boolean =
        runCatching {
            val launch =
                context.packageManager.getLaunchIntentForPackage(TermuxCommandHelper.TERMUX_PACKAGE)
                    ?: Intent().apply {
                        component =
                            ComponentName(
                                TermuxCommandHelper.TERMUX_PACKAGE,
                                "com.termux.app.TermuxActivity",
                            )
                    }
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launch)
            true
        }.getOrDefault(false)
}
