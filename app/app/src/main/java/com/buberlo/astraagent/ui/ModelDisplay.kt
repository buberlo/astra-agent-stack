package com.buberlo.astraagent.ui

fun modelDisplayLabel(raw: String?): String {
    val name = raw.orEmpty().trim().substringAfterLast('/').substringAfter("__")
    return (if (name.endsWith(".gguf", ignoreCase = true)) name.dropLast(5) else name)
        .ifBlank { "No model selected" }
}

fun initialHardwareSelection(liveBackend: String?, savedBackend: String): String =
    when (liveBackend) {
        "cpu", "vulkan", "hexagon" -> liveBackend
        else -> savedBackend
    }
