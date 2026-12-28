package com.buberlo.astraagent

import com.buberlo.astraagent.ui.BackgroundSurvivalChecklist
import com.buberlo.astraagent.ui.BackgroundSurvivalChecklist.Setting
import org.junit.Assert.assertEquals
import org.junit.Test

class BackgroundSurvivalChecklistTest {
    @Test
    fun countsOnlyVerifiableSettings() {
        val checklist = BackgroundSurvivalChecklist(true, true, true, true)
        assertEquals(listOf(Setting.BATTERY, Setting.NOTIFICATIONS, Setting.FULL_SCREEN, Setting.TERMUX),
            checklist.items.map { it.setting })
        assertEquals("4 of 4 ready", checklist.summary)
    }

    @Test
    fun everyCombinationMapsToTheCorrectActionAndSummary() {
        for (mask in 0..15) {
            val flags = List(4) { mask and (1 shl it) != 0 }
            val checklist = BackgroundSurvivalChecklist(flags[0], flags[1], flags[2], flags[3])
            assertEquals(flags, checklist.items.map { it.ready })
            assertEquals(flags.map { if (it) "Ready" else "Action Needed" }, checklist.items.map { it.status })
            assertEquals(mask.countOneBits(), checklist.readyCount)
            assertEquals("${mask.countOneBits()} of 4 ready", checklist.summary)
        }
    }
}
