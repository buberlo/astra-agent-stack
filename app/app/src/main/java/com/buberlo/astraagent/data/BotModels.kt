package com.buberlo.astraagent.data

import org.json.JSONArray
import org.json.JSONObject

data class BotAvatar(val kind: String = "icon", val value: String = "spark")

data class Bot(
    val id: String,
    val name: String,
    val description: String = "",
    val avatar: BotAvatar = BotAvatar(),
    val accentColor: String = "#38BDF8",
    val systemPrompt: String = "",
    val temperature: Double? = null,
    val maxTokens: Int? = null,
    val modelId: String? = null,
    val toolProfile: String = "all",
    val allowedTools: List<String>? = null,
    val memoryMode: String = "inherit",
    val starterPrompts: List<String> = emptyList(),
    val isBuiltin: Boolean = false,
    val sortOrder: Int = 0,
    val chatCount: Int = 0,
    val runningCount: Int = 0,
    val lastActivityAt: Double? = null,
)

data class ToolProfileInfo(
    val id: String,
    val label: String,
    val description: String = "",
    val tools: List<String> = emptyList(),
)

data class BotCreateRequest(
    val name: String,
    val description: String = "",
    val avatar: BotAvatar = BotAvatar(),
    val accentColor: String = "#38BDF8",
    val systemPrompt: String = "",
    val temperature: Double? = null,
    val maxTokens: Int? = null,
    val modelId: String? = null,
    val toolProfile: String = "all",
    val allowedTools: List<String>? = null,
    val memoryMode: String = "inherit",
    val starterPrompts: List<String> = emptyList(),
    val sortOrder: Int? = null,
)

data class BotUpdateRequest(
    val name: String? = null,
    val description: String? = null,
    val avatar: BotAvatar? = null,
    val accentColor: String? = null,
    val systemPrompt: String? = null,
    val temperature: Double? = null,
    val maxTokens: Int? = null,
    val modelId: String? = null,
    val toolProfile: String? = null,
    val allowedTools: List<String>? = null,
    val memoryMode: String? = null,
    val starterPrompts: List<String>? = null,
    val sortOrder: Int? = null,
    // PATCH distinguishes omitted overrides from explicitly restoring inheritance.
    val clearTemperature: Boolean = false,
    val clearMaxTokens: Boolean = false,
    val clearModelId: Boolean = false,
    val clearAllowedTools: Boolean = false,
)

fun defaultBotAstra() = Bot(
    id = "astra", name = "Astra", isBuiltin = true,
    starterPrompts = listOf("Build an Android app", "Check tablet status", "List workspace files", "Write a Python script"),
)

internal fun defaultToolProfiles(): List<ToolProfileInfo> {
    val coding = listOf(
        "read_file", "write_file", "edit_file", "list_dir", "search_files",
        "shell_exec", "command", "build_android_apk", "device_status", "http_get",
    )
    val memory = listOf("memory_save", "memory_search", "memory_forget")
    return listOf(
        ToolProfileInfo("all", "All tools", tools = coding + memory + "device_action"),
        ToolProfileInfo("coding", "Coding/APK", tools = coding),
        ToolProfileInfo("chat_only", "Chat only"),
        ToolProfileInfo("memory", "Memory", tools = memory + "device_status"),
        ToolProfileInfo("custom", "Custom"),
    )
}

private fun JSONArray.strings() = List(length()) { getString(it) }

internal fun JSONObject.parseBot() = Bot(
    id = getString("id"),
    name = getString("name"),
    description = optString("description", ""),
    avatar = optJSONObject("avatar")?.let { BotAvatar(it.optString("kind", "icon"), it.optString("value", "spark")) } ?: BotAvatar(),
    accentColor = optString("accent_color", "#38BDF8"),
    systemPrompt = optString("system_prompt", ""),
    temperature = if (isNull("temperature")) null else getDouble("temperature"),
    maxTokens = if (isNull("max_tokens")) null else getInt("max_tokens"),
    modelId = if (isNull("model_id")) null else getString("model_id"),
    toolProfile = optString("tool_profile", "all"),
    allowedTools = optJSONArray("allowed_tools")?.strings(),
    memoryMode = optString("memory_mode", "inherit"),
    starterPrompts = optJSONArray("starter_prompts")?.strings().orEmpty(),
    isBuiltin = optBoolean("is_builtin", false),
    sortOrder = optInt("sort_order", 0),
    chatCount = optInt("chat_count", 0),
    runningCount = optInt("running_count", 0),
    lastActivityAt = if (isNull("last_activity_at")) null else getDouble("last_activity_at"),
)

internal fun JSONObject.parseToolProfileInfo() = ToolProfileInfo(
    id = getString("id"),
    label = getString("label"),
    description = optString("description", ""),
    tools = optJSONArray("tools")?.strings().orEmpty(),
)

internal fun BotCreateRequest.toJson() = BotUpdateRequest(
    name, description, avatar, accentColor, systemPrompt, temperature, maxTokens,
    modelId, toolProfile, allowedTools, memoryMode, starterPrompts, sortOrder,
).toJson()

internal fun BotUpdateRequest.toJson() = JSONObject().apply {
    name?.let { put("name", it) }
    description?.let { put("description", it) }
    avatar?.let { put("avatar", JSONObject().put("kind", it.kind).put("value", it.value)) }
    accentColor?.let { put("accent_color", it) }
    systemPrompt?.let { put("system_prompt", it) }
    if (temperature != null || clearTemperature) put("temperature", temperature ?: JSONObject.NULL)
    if (maxTokens != null || clearMaxTokens) put("max_tokens", maxTokens ?: JSONObject.NULL)
    if (modelId != null || clearModelId) put("model_id", modelId ?: JSONObject.NULL)
    toolProfile?.let { put("tool_profile", it) }
    if (allowedTools != null || clearAllowedTools) {
        put("allowed_tools", allowedTools?.let { JSONArray(it) } ?: JSONObject.NULL)
    }
    memoryMode?.let { put("memory_mode", it) }
    starterPrompts?.let { put("starter_prompts", JSONArray(it)) }
    sortOrder?.let { put("sort_order", it) }
}
