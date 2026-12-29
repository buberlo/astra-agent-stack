package com.buberlo.astraagent.ui

import com.buberlo.astraagent.data.ModelInfo

private val shardSuffix = Regex("""-\d{5}-of-\d{5}$""", RegexOption.IGNORE_CASE)
private val shardProgress = Regex("""Shard\s+(\d+/\d+)\s*·\s*(\d+(?:\.\d+)?)%""", RegexOption.IGNORE_CASE)

fun shardProgressLabel(message: String): String? = shardProgress.find(message)?.let {
    "Shard ${it.groupValues[1]} · ${it.groupValues[2]}%"
}

fun modelOffloadBadge(model: ModelInfo): String? = buildList {
    if (model.offloadProfile?.contains("ssd", true) == true || model.isQwen4) add("SSD/UFS Offload")
    if (model.shardCount > 1) add("${model.shardCount} shards")
}.joinToString(" · ").ifEmpty { null }

fun modelDisplayLabel(raw: String?): String {
    val name = raw.orEmpty().trim().substringAfterLast('/').substringAfter("__")
    return modelCardLabel(name)
}

fun modelCardLabel(name: String): String =
    (if (name.endsWith(".gguf", ignoreCase = true)) name.dropLast(5) else name)
        .replace(shardSuffix, "")
        .ifBlank { "No model selected" }

fun initialHardwareSelection(liveBackend: String?, savedBackend: String): String =
    when (liveBackend) {
        "cpu", "vulkan", "hexagon" -> liveBackend
        else -> savedBackend
    }

fun friendlyModelName(raw: String?): String =
    modelDisplayLabel(raw)
        .replace(Regex("(?i)[-_]Q[0-9]+(?:_[A-Z0-9]+)*$"), "")
        .replace('-', ' ')
