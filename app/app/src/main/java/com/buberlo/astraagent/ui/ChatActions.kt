package com.buberlo.astraagent.ui

internal data class StarterPrompt(val label: String, val prompt: String)

internal val starterPrompts = listOf(
    StarterPrompt("Build an Android app", "Build a simple countdown timer Android app in the workspace and compile it to an APK."),
    StarterPrompt("Check tablet status", "Check the current tablet status, memory, and workspace setup."),
    StarterPrompt("List workspace files", "List all files currently in my workspace and summarize what is there."),
    StarterPrompt("Write a Python script", "Write a clean Python helper script in the workspace to inspect and summarize local files."),
)

internal fun toolLabel(name: String, success: Boolean?) = when (name) {
    "shell_exec" -> if (success == true) "Ran command" else "Run command"
    "write_file" -> if (success == true) "Wrote file" else "Write file"
    "read_file" -> "Read file"
    "edit_file" -> if (success == true) "Edited file" else "Edit file"
    "build_android_apk" -> if (success == true) "Built Android APK" else "Build Android APK"
    "memory_save" -> if (success == true) "Saved memory" else "Save memory"
    "memory_search" -> "Search memories"
    "memory_forget" -> "Forget memory"
    "device_action" -> "Propose device action"
    "device_status" -> "Tablet status"
    "list_dir" -> "Workspace files"
    else -> name
}
