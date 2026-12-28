package com.buberlo.astraagent

import com.buberlo.astraagent.ui.SetupStep
import com.buberlo.astraagent.ui.computeSetupReadiness
import org.junit.Assert.*
import org.junit.Test

class SetupReadinessTest {
    @Test
    fun firstMissingStepWinsForEveryCombination() {
        val steps = SetupStep.entries
        for (mask in 0 until (1 shl steps.size)) {
            val checks = steps.mapIndexed { index, _ -> mask and (1 shl index) != 0 }
            val result = computeSetupReadiness(
                termuxInstalled = checks[0], apiInstalled = checks[1], allowExternalApps = checks[2],
                daemonReachable = checks[3], localEngineInstalled = checks[4],
                keepScreenAwake = true, fullScreenGranted = checks[5],
            )
            assertEquals(6, result.totalRequired)
            assertEquals(checks.count { it }, result.readyCount)
            assertEquals(checks.all { it }, result.allRequiredReady)
            assertEquals(steps.getOrNull(checks.indexOf(false)), result.nextStep)
        }
    }

    @Test
    fun optionalComponentsAndUnusedPermissionNeverBlockReadiness() {
        for (builder in listOf(false, true)) for (model in listOf(false, true)) {
            val result = computeSetupReadiness(true, true, true, true, true,
                keepScreenAwake = false, fullScreenGranted = false, builderInstalled = builder, modelInstalled = model)
            assertEquals(5, result.totalRequired)
            assertEquals(5, result.readyCount)
            assertTrue(result.allRequiredReady)
            assertNull(result.nextStep)
            assertEquals(builder, result.builderInstalled)
            assertEquals(model, result.modelInstalled)
        }
    }

    @Test
    fun copyingAllowsBootstrapButNeverConfirmsAccess() {
        fun summary(online: Boolean) = computeSetupReadiness(true, true, false, online, false,
            keepScreenAwake = false, fullScreenGranted = false, commandCopied = true)
        assertEquals(SetupStep.BACKGROUND, summary(false).nextStep)
        assertEquals(2, summary(false).readyCount)
        assertEquals(SetupStep.COMMANDS, summary(true).nextStep)
    }
}
