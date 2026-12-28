package com.buberlo.astraagent

import com.buberlo.astraagent.data.Bot
import com.buberlo.astraagent.data.TaskSummary
import com.buberlo.astraagent.data.defaultBotAstra
import com.buberlo.astraagent.data.parseBotList
import com.buberlo.astraagent.ui.*
import com.buberlo.astraagent.ui.screens.botNameError
import com.buberlo.astraagent.ui.screens.chatTopBarTitle
import com.buberlo.astraagent.ui.screens.duplicateBotName
import com.buberlo.astraagent.viewmodel.AgentUiState
import com.buberlo.astraagent.viewmodel.selectedBotAfterRefresh
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ChatSidebarLogicTest {
    @Test fun sheetBackReturnsToChatsBeforeDismissing() {
        assertEquals(SidebarPage.Chats, SidebarPage.Bots.onBack())
        assertNull(SidebarPage.Chats.onBack())
    }

    @Test fun titlePrefersCleanedTitleAndCollapsesWhitespace() {
        assertEquals("Plan the trip", chatListTitle("  Plan\n\t the\u00a0  trip  ", "Preview"))
        assertEquals("Meet at 3:00", chatListTitle(" > ### User: **Meet at 3:00**"))
        assertEquals("Fix this", chatListTitle(" - * “pRoMpT: Fix this”"))
        assertEquals("Build it", chatListTitle("```\nUser: \"Build it\"\n```"))
        assertEquals("Explain C# and -1", chatListTitle("Explain C# and -1"))
    }

    @Test fun titlePreservesCodeAndInlineOrUnclosedDelimiters() {
        for (text in listOf(
            "#1 bug", "#include <stdio.h>", ">50% RAM", "*ngIf crash",
            "**Fix** the build", "\"Hello\" world", "`foo` bar", "**Fix** and **deploy**",
            "'unclosed", "“Hello\" header", "`unclosed", "**partial*",
        )) {
            assertEquals(text, chatListTitle(text))
            assertEquals(text, chatListTitle("", "Prompt: $text"))
        }
    }

    @Test fun titleStripsOnlySeparatedMarkersAndCompleteWrappers() {
        assertEquals("Title", chatListTitle("# Title"))
        assertEquals("quote", chatListTitle(">\tquote"))
        assertEquals("Fix the build", chatListTitle("User: **Fix the build**"))
        assertEquals("Hello", chatListTitle("\"Hello\""))
        assertEquals("foo", chatListTitle("`foo`"))
        assertEquals("Hello", chatListTitle("‘Hello’"))
    }

    @Test fun titleFallsBackToCleanedPreviewThenNewChat() {
        assertEquals("Next steps", chatListTitle("  \n", "Prompt: > Next\nsteps"))
        assertEquals("Preview", chatListTitle("# User: ", "Preview"))
        assertEquals("New chat", chatListTitle(" \n\t ", "   "))
        assertEquals("New chat", chatListTitle("```"))
    }

    @Test fun titleTruncatesOnlyWhenNeededAndKeepsWholeCodePoints() {
        val exact = "a".repeat(80)
        assertEquals(exact, chatListTitle(exact))
        assertEquals("a".repeat(79) + "…", chatListTitle(exact + "b"))
        assertEquals("😀".repeat(79) + "…", chatListTitle("😀".repeat(90)))
    }

    @Test fun relativeTimeUsesElapsedSecondsAndLocalDateAfterAWeek() {
        val updated = LocalDate.of(2025, 12, 12).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() + 500
        fun after(seconds: Long) = relativeChatTime(updated / 1000.0, updated + seconds * 1000)
        assertEquals("now", after(-90))
        assertEquals("now", after(59))
        assertEquals("1m", after(60))
        assertEquals("2m", after(125))
        assertEquals("59m", after(3599))
        assertEquals("1h", after(3600))
        assertEquals("23h", after(86_399))
        assertEquals("1d", after(86_400))
        assertEquals("6d", after(7 * 86_400 - 1))
        assertEquals("Dec 12", after(7 * 86_400))
        assertEquals("Dec 12, 2025", after(31 * 86_400))
    }

    @Test fun invalidAndExtremeTimestampsAreSafe() {
        for (seconds in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
            -Double.MAX_VALUE, Double.MAX_VALUE)) {
            assertEquals("", relativeChatTime(seconds, Long.MAX_VALUE))
        }
        assertEquals("now", relativeChatTime(1.0, Long.MIN_VALUE))
        assertTrue(relativeChatTime(1.0, Long.MAX_VALUE).isNotBlank())
    }

    @Test fun timestampLabelsExpandForSpeech() {
        assertEquals("5 minutes ago", spokenChatTime("5m"))
        assertEquals("1 hour ago", spokenChatTime("1h"))
        assertEquals("3 days ago", spokenChatTime("3d"))
        assertEquals("Dec 12, 2025", spokenChatTime("Dec 12, 2025"))
    }

    @Test fun indicatorDistinguishesActiveAndFailedWork() {
        for (status in listOf("running", "queued")) assertEquals(ChatIndicator.Running, chatIndicator(status))
        for (status in listOf("failed", "error")) assertEquals(ChatIndicator.Failed, chatIndicator(status))
        for (status in listOf("completed", "waiting", "cancelled", "")) assertEquals(ChatIndicator.None, chatIndicator(status))
    }

    @Test fun botStatusPrioritizesConfirmationAndAnnouncesSelection() {
        assertEquals(ChatIndicator.Waiting, botIndicator("waiting", running = true))
        assertEquals(ChatIndicator.Failed, botIndicator("failed", running = false))
        assertEquals(ChatIndicator.Running, botIndicator("completed", running = true))
        assertEquals(ChatIndicator.Running, botIndicator("queued", running = false))
        assertEquals("Selected, Running", ChatIndicator.Running.description(true))
        assertEquals("Selected, Waiting", ChatIndicator.Waiting.description(true))
        assertEquals("Selected, Failed", ChatIndicator.Failed.description(true))
        assertEquals("Failed", ChatIndicator.Failed.description(false))
        assertNull(ChatIndicator.None.description(true))
    }

    @Test fun topBarOnlyOffersBotControlsWhenSidebarIsHidden() {
        assertFalse(showTopBarBotControls(sidebarVisible = true))
        assertTrue(showTopBarBotControls(sidebarVisible = false))
    }

    @Test fun topBarFallsBackToTheActiveChatsPreview() {
        val bot = defaultBotAstra()
        val task = TaskSummary("a", "User: ", "completed", 1, 0.0, 0.0, "Prompt: **Next steps**")
        val state = AgentUiState(
            activeTaskId = task.id, activeTaskTitle = task.title,
            tasks = listOf(task.copy(id = "b", preview = "Other chat"), task),
        )
        assertEquals("Next steps", state.chatTopBarTitle(bot))
        assertEquals("Next steps", state.copy(activeTaskTitle = "").chatTopBarTitle(bot))
        assertEquals("Title", state.copy(activeTaskTitle = "# Title").chatTopBarTitle(bot))
        assertEquals("New chat", state.copy(tasks = emptyList()).chatTopBarTitle(bot))
        assertEquals(bot.name, state.copy(activeTaskId = null).chatTopBarTitle(bot))
    }

    @Test fun archivedSelectionRequiresAnExplicitVisitDuringThisSession() {
        val initial = listOf(defaultBotAstra())
        val writer = Bot("writer", "Writer", isBuiltin = true)
        val active = initial + writer
        val archived = initial + writer.copy(isArchived = true)
        assertEquals("astra", selectedBotAfterRefresh("writer", initial, archived))
        assertEquals("astra", selectedBotAfterRefresh("writer", active, archived))
        assertEquals("astra", selectedBotAfterRefresh("writer", archived, initial))
        assertEquals("writer", selectedBotAfterRefresh("writer", archived, archived))
        assertEquals("writer", selectedBotAfterRefresh("writer", archived, active))
        assertEquals("writer", selectedBotAfterRefresh("writer", initial, active))
    }

    @Test fun duplicateNamesFitEvenAfterNumberingAndKeepWholeCodePoints() {
        val base = "x".repeat(40)
        val first = duplicateBotName(base, emptyList())
        assertEquals("x".repeat(35) + " copy", first)
        assertEquals("x".repeat(33) + " copy 2", duplicateBotName(base, listOf(Bot("id", first.uppercase()))))
        assertEquals("x".repeat(34) + " copy", duplicateBotName("x".repeat(34) + "😀", emptyList()))
    }

    @Test fun archiveKeepsSavedChatsAndResettableBotsWithoutReservingNames() {
        assertTrue(JSONObject().parseBotList(archived = true).isEmpty())
        val bots = JSONObject("""{"bots":[
            {"id":"writer","is_builtin":true},
            {"id":"lab","name":"Lab","chat_count":2},
            {"id":"unused"}
        ]}""").parseBotList(archived = true)
        assertEquals(listOf("writer", "lab"), bots.map { it.id })
        assertTrue(bots.all { it.isArchived })
        assertNull(botNameError("Lab", null, bots))
    }
}
