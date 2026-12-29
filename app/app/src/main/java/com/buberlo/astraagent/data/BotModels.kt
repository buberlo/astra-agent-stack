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
    val isArchived: Boolean = false,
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
        "read_file", "write_file", "edit_file", "list_dir", "search_files", "workspace_search",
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

private fun JSONArray.strings() = (0 until length()).mapNotNull {
    if (isNull(it)) null else optString(it, "").takeIf(String::isNotBlank)
}

// Android's optString can stringify JSONObject.NULL as "null".
private fun JSONObject.stringOr(key: String, fallback: String = "") =
    if (isNull(key)) fallback else optString(key, fallback)

internal fun JSONObject.parseBot(): Bot {
    val id = stringOr("id")
    return Bot(
        id = id,
        name = stringOr("name").ifBlank { id },
        description = stringOr("description"),
        avatar = optJSONObject("avatar")?.let {
            BotAvatar(it.stringOr("kind", "icon"), it.stringOr("value", "spark"))
        } ?: BotAvatar(),
        accentColor = stringOr("accent_color", "#38BDF8"),
        systemPrompt = stringOr("system_prompt"),
        temperature = optDouble("temperature").takeIf(Double::isFinite),
        maxTokens = optInt("max_tokens").takeIf { it > 0 },
        modelId = stringOr("model_id").takeIf(String::isNotBlank),
        toolProfile = stringOr("tool_profile", "all"),
        allowedTools = optJSONArray("allowed_tools")?.strings(),
        memoryMode = stringOr("memory_mode", "inherit"),
        starterPrompts = optJSONArray("starter_prompts")?.strings().orEmpty(),
        isBuiltin = optBoolean("is_builtin", false),
        sortOrder = optInt("sort_order", 0),
        chatCount = optInt("chat_count", 0),
        runningCount = optInt("running_count", 0),
        lastActivityAt = optDouble("last_activity_at").takeIf(Double::isFinite),
    )
}

internal fun JSONObject.parseToolProfileInfo(): ToolProfileInfo {
    val id = stringOr("id")
    return ToolProfileInfo(
        id = id,
        label = stringOr("label").ifBlank { id },
        description = stringOr("description"),
        tools = optJSONArray("tools")?.strings().orEmpty(),
    )
}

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
