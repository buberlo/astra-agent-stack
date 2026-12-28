package com.buberlo.astraagent

import com.buberlo.astraagent.data.AstraJsonParser
import com.buberlo.astraagent.data.DaemonSyncLogic
import com.buberlo.astraagent.ui.daemonSyncActionState
import com.buberlo.astraagent.ui.externalAppsBannerState
import com.buberlo.astraagent.data.LlamaServerStatus
import com.buberlo.astraagent.ui.SetupActionEmphasis
import com.buberlo.astraagent.ui.bootstrapActionState
import com.buberlo.astraagent.ui.hasLiveServer
import com.buberlo.astraagent.ui.llamaBuildActionState
import com.buberlo.astraagent.ui.termuxAppActionState
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SetupActionStateTest {
    @Test
    fun installedActionsNeedConfirmation() {
        val actions = listOf(
            termuxAppActionState(true, false, "Termux"),
            termuxAppActionState(true, false, "Termux:API"),
            bootstrapActionState(true, false),
            llamaBuildActionState(true, false, true, false),
        )
        assertEquals(listOf("Reinstall Termux", "Reinstall Termux:API", "Reinstall stack", "Rebuild llama-server"), actions.map { it.label })
        actions.forEach {
            assertEquals("Installed", it.statusLabel)
            assertEquals(SetupActionEmphasis.SECONDARY, it.emphasis)
            assertTrue(it.enabled && it.requiresConfirmation)
        }
    }

    @Test
    fun missingAndUnknownOfferFirstInstall() {
        val actions = listOf(
            termuxAppActionState(false, false, "Termux"),
            bootstrapActionState(false, false),
            llamaBuildActionState(false, false, true, false),
            llamaBuildActionState(null, false, true, false),
            llamaBuildActionState(true, false, false, false),
        )
        assertEquals(listOf("Missing", "Unknown", "Missing", "Unknown", "Unknown"), actions.map { it.statusLabel })
        actions.forEach {
            assertEquals(SetupActionEmphasis.PRIMARY, it.emphasis)
            assertTrue(it.enabled)
            assertFalse(it.requiresConfirmation)
        }
    }

    @Test
    fun runningServerTakesPrecedenceOverAbsentOrUnknownBinary() {
        listOf(false, null).forEach {
            assertTrue(llamaBuildActionState(it, true, true, false).requiresConfirmation)
        }
    }

    @Test
    fun anyLiveServerSignalCounts() {
        assertTrue(LlamaServerStatus(running = true).hasLiveServer)
        assertTrue(LlamaServerStatus(healthy = true).hasLiveServer)
        assertTrue(LlamaServerStatus(pid = 42).hasLiveServer)
        assertFalse(LlamaServerStatus(pid = 0).hasLiveServer)
        assertFalse(LlamaServerStatus().hasLiveServer)
    }

    @Test
    fun busyActionsAreDisabled() {
        for (installed in listOf(true, false)) {
            val actions = listOf(
                termuxAppActionState(installed, true, "Termux"),
                bootstrapActionState(installed, true),
                llamaBuildActionState(installed, false, true, true),
            )
            assertEquals(listOf("Installing…", "Installing…", "Building…"), actions.map { it.label })
            actions.forEach { assertFalse(it.enabled) }
        }
    }

    @Test
    fun binaryStatusIsOptional() {
        fun parse(server: String) = AstraJsonParser.parseStatus(JSONObject("""{"llama_server":$server}""")).llamaServer.binaryInstalled
        assertNull(parse("{}"))
        assertNull(parse("""{"binary_installed":null}"""))
        assertEquals(false, parse("""{"binary_installed":false}"""))
        assertEquals(true, parse("""{"binary_installed":true}"""))
    }

    @Test
    fun daemonSourcesUpToDateOfferMutedReinstall() {
        val state = daemonSyncActionState(DaemonSyncLogic.Decision.UP_TO_DATE, true, false)
        assertEquals("Reinstall daemon", state.label)
        assertEquals("Up to date", state.statusLabel)
        assertEquals(SetupActionEmphasis.SECONDARY, state.emphasis)
        assertTrue(state.requiresConfirmation)
        assertTrue(state.enabled)
    }

    @Test
    fun daemonSourcesOutdatedOrUnknownOfferUpdate() {
        val outdated = daemonSyncActionState(DaemonSyncLogic.Decision.SYNC, true, false)
        assertEquals("Update daemon", outdated.label)
        assertEquals("Update available", outdated.statusLabel)
        val offline = daemonSyncActionState(DaemonSyncLogic.Decision.SYNC, false, false)
        assertEquals("Install / update daemon", offline.label)
        assertEquals("Unknown", offline.statusLabel)
        listOf(outdated, offline).forEach {
            assertEquals(SetupActionEmphasis.PRIMARY, it.emphasis)
            assertFalse(it.requiresConfirmation)
            assertTrue(it.enabled)
        }
    }

    @Test
    fun newerDaemonSourcesDisableManualSync() {
        val state = daemonSyncActionState(DaemonSyncLogic.Decision.DAEMON_NEWER, true, false)
        assertEquals("Newer", state.statusLabel)
        assertEquals(SetupActionEmphasis.SECONDARY, state.emphasis)
        assertFalse(state.enabled)
    }

    @Test
    fun busyDaemonSyncIsDisabled() {
        val state = daemonSyncActionState(DaemonSyncLogic.Decision.UP_TO_DATE, true, true)
        assertEquals("Updating…", state.label)
        assertFalse(state.enabled)
    }

    @Test
    fun externalAppsEnabledShowsMutedDisabledEnabledButton() {
        val state = externalAppsBannerState(allowExternalAppsEnabled = true)
        assertTrue(state.enabled)
        assertFalse(state.warning)
        assertEquals("Enabled", state.buttonLabel)
        assertFalse(state.buttonEnabled)
        assertEquals("Enabled", state.statusPill)
        assertEquals("RUN_COMMAND is enabled in ~/.termux/termux.properties.", state.subtitle)
    }

    @Test
    fun externalAppsEnabledIgnoresCopiedFeedback() {
        val state = externalAppsBannerState(allowExternalAppsEnabled = true, copied = true)
        assertEquals("Enabled", state.buttonLabel)
        assertFalse(state.buttonEnabled)
    }

    @Test
    fun externalAppsDisabledKeepsAmberEnablePrompt() {
        val state = externalAppsBannerState(allowExternalAppsEnabled = false)
        assertFalse(state.enabled)
        assertTrue(state.warning)
        assertEquals("Enable allow-external-apps", state.title)
        assertEquals("Enable", state.buttonLabel)
        assertTrue(state.buttonEnabled)
        assertNull(state.statusPill)
    }

    @Test
    fun externalAppsTapShowsCopiedFeedback() {
        val state = externalAppsBannerState(allowExternalAppsEnabled = false, copied = true)
        assertEquals("Copied", state.buttonLabel)
        assertTrue(state.buttonEnabled)
        assertTrue(state.warning)
        assertTrue(state.subtitle.startsWith("Copied."))
    }
}
