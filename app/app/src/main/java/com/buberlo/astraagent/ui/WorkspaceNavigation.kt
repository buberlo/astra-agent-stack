package com.buberlo.astraagent.ui

import com.buberlo.astraagent.data.WorkspaceEntry

data class WorkspaceCrumb(val label: String, val path: String)

fun workspaceBreadcrumbs(directory: String): List<WorkspaceCrumb> = buildList {
    add(WorkspaceCrumb("Workspace", "."))
    var path = ""
    for (part in directory.split('/')) {
        if (part.isEmpty() || part == ".") continue
        path = if (path.isEmpty()) part else "$path/$part"
        add(WorkspaceCrumb(part, path))
    }
}

fun workspaceChildren(directory: String, entries: List<WorkspaceEntry>): List<WorkspaceEntry> =
    entries.filter {
        it.relPath.substringBeforeLast('/', ".") == directory.ifEmpty { "." } &&
            !(it.isDir && it.name == ".tmp")
    }.sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }, { it.name }))
