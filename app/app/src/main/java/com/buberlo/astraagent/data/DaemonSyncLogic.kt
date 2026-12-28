package com.buberlo.astraagent.data

/**
 * Pure-Kotlin logic for keeping the Termux daemon sources in sync with the APK.
 * Android-free so JVM unit tests can cover decisions and the Termux command.
 */
object DaemonSyncLogic {
    const val ASSET_TARBALL = "astra-repo.tgz"
    const val ASSET_SCRIPT = "sync-daemon-sources.sh"
    const val EXTRA_STDIN = "com.termux.RUN_COMMAND_STDIN"

    enum class Decision {
        /** Daemon is missing/unreachable or reports an older version: install bundled sources. */
        SYNC,

        /** Daemon reports the app version. */
        UP_TO_DATE,

        /** Daemon reports a newer version than the app: never downgrade automatically. */
        DAEMON_NEWER,
    }

    fun decide(daemonReachable: Boolean, daemonVersion: String?, appVersion: String): Decision {
        if (!daemonReachable) return Decision.SYNC
        val cmp = AppUpdateLogic.compareVersions(daemonVersion, appVersion) ?: return Decision.SYNC
        return when {
            cmp < 0 -> Decision.SYNC
            cmp > 0 -> Decision.DAEMON_NEWER
            else -> Decision.UP_TO_DATE
        }
    }

    fun isSafeVersion(version: String): Boolean = Regex("""^[0-9A-Za-z][0-9A-Za-z._+-]{0,63}$""").matches(version)

    /**
     * Bash command executed by Termux. stdin carries two base64 lines: this repo's
     * sync script, then the runtime-sources tarball. Both are decoded into
     * ~/.astra-agent-stack/incoming and the script installs the tarball.
     */
    fun buildSyncCommand(appVersion: String): String {
        require(isSafeVersion(appVersion)) { "Unsafe app version: $appVersion" }
        return "export PATH=/data/data/com.termux/files/usr/bin:\$PATH; set -e; " +
            "d=\"\$HOME/.astra-agent-stack/incoming\"; " +
            "mkdir -p \"\$d\"; " +
            "IFS= read -r astra_script_b64; " +
            "printf '%s' \"\$astra_script_b64\" | base64 -d > \"\$d/sync-daemon-sources.sh\"; " +
            "base64 -d > \"\$d/astra-repo.tar.gz\"; " +
            "bash \"\$d/sync-daemon-sources.sh\" \"\$d/astra-repo.tar.gz\" '$appVersion'"
    }

    /** Two base64 lines (no wraps): the sync script and the tarball. */
    fun buildStdinPayload(script: ByteArray, tarball: ByteArray, encode: (ByteArray) -> String): String =
        encode(script) + "\n" + encode(tarball) + "\n"

    /** True if the configured daemon URL points at this device (loopback). */
    fun isLocalDaemonUrl(baseUrl: String): Boolean {
        val host =
            baseUrl.trim()
                .removePrefix("http://")
                .removePrefix("https://")
                .substringBefore('/')
                .substringBefore(':')
                .lowercase()
        return host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]"
    }

    fun describeVersions(daemonReachable: Boolean, daemonVersion: String?, appVersion: String): String {
        val daemon =
            when {
                !daemonReachable -> "offline"
                daemonVersion.isNullOrBlank() -> "unknown"
                else -> daemonVersion
            }
        return "Daemon $daemon · App $appVersion"
    }
}
