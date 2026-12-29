package com.buberlo.astraagent.ui

internal fun toolLabel(name: String, success: Boolean?) = when (name) {
    "shell_exec" -> if (success == true) "Ran command" else "Run command"
    "write_file" -> if (success == true) "Wrote file" else "Write file"
    "read_file" -> "Read file"
    "edit_file" -> if (success == true) "Edited file" else "Edit file"
    "build_android_apk" -> if (success == true) "Built Android APK" else "Build Android APK"
    "memory_save" -> if (success == true) "Saved memory" else "Save memory"
    "memory_search" -> "Search memories"
    "workspace_search" -> "Search workspace index"
    "memory_forget" -> "Forget memory"
    "device_action" -> "Propose device action"
    "device_status" -> "Tablet status"
    "list_dir" -> "Workspace files"
    else -> name
}
