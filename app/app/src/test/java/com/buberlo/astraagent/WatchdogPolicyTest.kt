package com.buberlo.astraagent

import com.buberlo.astraagent.data.TermuxCommandHelper
import com.buberlo.astraagent.service.WatchdogPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchdogPolicyTest {
    private val policy = WatchdogPolicy()

    @Test
    fun onlyConsecutiveProvisionedMissesCount() {
        assertEquals(45_000L, WatchdogPolicy.CHECK_INTERVAL_MS)
        repeat(10) { assertFalse(policy.missed(it * 45_000L, false)) }
        assertFalse(policy.missed(450_000, true))
        policy.healthy()
        assertFalse(policy.missed(495_000, true))
        assertTrue(policy.missed(540_000, true))
    }

    @Test
    fun repeatedFailuresDoubleDelayUpToFiveMinutes() {
        assertFalse(policy.missed(0, true))
        var now = 45_000L
        assertTrue(policy.missed(now, true))
        for (delay in listOf(45_000L, 90_000L, 180_000L, 300_000L)) {
            now += delay
            assertFalse(policy.missed(now - 1, true))
            assertTrue(policy.missed(now, true))
        }
        assertFalse(policy.missed(now + 300_000, true))
    }

    @Test
    fun healthyResetsBackoffButPreservesMinimumCooldown() {
        assertFalse(policy.missed(0, true))
        assertTrue(policy.missed(45_000, true))
        assertTrue(policy.missed(90_000, true))
        policy.healthy()
        assertFalse(policy.missed(91_000, true))
        assertFalse(policy.missed(134_999, true))
        assertTrue(policy.missed(135_000, true))
        assertTrue(policy.missed(180_000, true))
    }

    @Test
    fun rollingLimitSurvivesFlappingAndExpiresOneAttemptAtATime() {
        repeat(5) {
            val time = it * 90_000L
            policy.healthy()
            assertFalse(policy.missed(time, true))
            assertTrue(policy.missed(time + 45_000, true))
        }
        policy.healthy()
        assertFalse(policy.missed(1_800_000, true))
        assertFalse(policy.missed(1_844_999, true))
        assertTrue(policy.missed(1_845_000, true))
        assertFalse(policy.missed(1_890_000, true))
        assertTrue(policy.missed(1_935_000, true))
    }

    @Test
    fun bootAndWatchdogShareRestartBudget() {
        assertTrue(policy.reserveRestart(0))
        assertFalse(policy.reserveRestart(1))
        assertFalse(policy.missed(2, true))
        assertFalse(policy.missed(44_999, true))
        assertTrue(policy.missed(45_000, true))
        assertFalse(policy.reserveRestart(90_000))
    }

    @Test
    fun automaticRestartChecksForARacingSession() {
        val automatic = TermuxCommandHelper.buildRecoveryCommand()
        assertTrue(automatic.contains("/api/health"))
        assertTrue(automatic.contains(">/dev/null || { " + TermuxCommandHelper.buildStartDaemonCommand()))
        assertFalse(automatic.contains("--fail"))
        assertTrue(automatic.contains("tmux new-session -d -s astra-daemon"))
        assertTrue(automatic.contains("exec python -m astra_daemon"))
        assertTrue(TermuxCommandHelper.buildStartDaemonCommand().contains("kill-session"))
    }
}
