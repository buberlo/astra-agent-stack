package com.buberlo.astraagent

import com.buberlo.astraagent.data.DaemonSyncLogic
import com.buberlo.astraagent.data.DaemonSyncLogic.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

class DaemonSyncLogicTest {
    @Test
    fun decidesSyncWhenDaemonMissingOrOlder() {
        assertEquals(Decision.SYNC, DaemonSyncLogic.decide(false, "1.4.0", "1.4.0"))
        assertEquals(Decision.SYNC, DaemonSyncLogic.decide(true, "1.3.0", "1.4.0"))
        assertEquals(Decision.SYNC, DaemonSyncLogic.decide(true, "", "1.4.0"))
        assertEquals(Decision.SYNC, DaemonSyncLogic.decide(true, "garbage", "1.4.0"))
    }

    @Test
    fun decidesUpToDateOrNewer() {
        assertEquals(Decision.UP_TO_DATE, DaemonSyncLogic.decide(true, "1.4.0", "1.4.0"))
        assertEquals(Decision.UP_TO_DATE, DaemonSyncLogic.decide(true, "v1.4", "1.4.0"))
        assertEquals(Decision.DAEMON_NEWER, DaemonSyncLogic.decide(true, "1.5.0", "1.4.0"))
    }

    @Test
    fun commandDecodesStdinAndPassesVersion() {
        val cmd = DaemonSyncLogic.buildSyncCommand("1.4.0")
        assertTrue(cmd.contains("base64 -d"))
        assertTrue(cmd.contains("sync-daemon-sources.sh"))
        assertTrue(cmd.endsWith("'1.4.0'"))
        assertEquals(0, ProcessBuilder("bash", "-n", "-c", cmd).start().waitFor())
    }

    @Test
    fun rejectsUnsafeVersion() {
        assertFalse(DaemonSyncLogic.isSafeVersion("1.4.0'; rm -rf ~"))
        assertTrue(DaemonSyncLogic.isSafeVersion("1.4.0"))
    }

    @Test
    fun stdinPayloadRoundTrips() {
        val script = "#!/usr/bin/env bash\necho hi\n".toByteArray()
        val tar = ByteArray(1000) { (it % 251).toByte() }
        val payload = DaemonSyncLogic.buildStdinPayload(script, tar) { Base64.getEncoder().encodeToString(it) }
        val lines = payload.trimEnd('\n').split('\n')
        assertEquals(2, lines.size)
        assertTrue(script.contentEquals(Base64.getDecoder().decode(lines[0])))
        assertTrue(tar.contentEquals(Base64.getDecoder().decode(lines[1])))
    }

    @Test
    fun describesVersions() {
        assertEquals("Daemon 1.3.0 · App 1.4.0", DaemonSyncLogic.describeVersions(true, "1.3.0", "1.4.0"))
        assertEquals("Daemon offline · App 1.4.0", DaemonSyncLogic.describeVersions(false, "1.3.0", "1.4.0"))
    }

    @Test
    fun syncScriptShipsInRepo() {
        val script = File("../../termux/sync-daemon-sources.sh")
        assertTrue("sync script missing: ${script.absolutePath}", script.isFile)
    }

    @Test
    fun detectsLocalDaemonUrl() {
        assertTrue(DaemonSyncLogic.isLocalDaemonUrl("http://127.0.0.1:8765"))
        assertTrue(DaemonSyncLogic.isLocalDaemonUrl("http://localhost:8765/"))
        assertFalse(DaemonSyncLogic.isLocalDaemonUrl("http://192.168.178.110:8765"))
    }
}
