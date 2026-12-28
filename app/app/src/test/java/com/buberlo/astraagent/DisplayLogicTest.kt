package com.buberlo.astraagent

import com.buberlo.astraagent.data.WorkspaceEntry
import com.buberlo.astraagent.ui.initialHardwareSelection
import com.buberlo.astraagent.ui.modelDisplayLabel
import com.buberlo.astraagent.ui.workspaceBreadcrumbs
import com.buberlo.astraagent.ui.workspaceChildren
import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayLogicTest {
    @Test
    fun modelNames() {
        assertEquals("Qwen3-4B-Instruct-2507-Q4_K_M",
            modelDisplayLabel("qwen3-4b-instruct-q4__Qwen3-4B-Instruct-2507-Q4_K_M.gguf"))
        assertEquals("plain", modelDisplayLabel("plain.gguf"))
        assertEquals("a__b", modelDisplayLabel("/a__dir/models/id__a__b.GGUF"))
        assertEquals("plain.bin", modelDisplayLabel("/models/plain.bin"))
        listOf(null, "", "  ").forEach { assertEquals("No model selected", modelDisplayLabel(it)) }
    }

    @Test
    fun hardwarePrefersKnownBackend() {
        for (id in listOf("cpu", "hexagon", "vulkan")) {
            assertEquals(id, initialHardwareSelection(id, "saved"))
        }
        for (id in listOf(null, "", "unknown")) {
            assertEquals("vulkan", initialHardwareSelection(id, "vulkan"))
        }
    }

    @Test
    fun breadcrumbsIncludeRootAndParentPaths() {
        assertEquals(listOf("Workspace"), workspaceBreadcrumbs(".").map { it.label })
        val crumbs = workspaceBreadcrumbs("astra-synth/build")
        assertEquals(listOf("Workspace", "astra-synth", "build"), crumbs.map { it.label })
        assertEquals(listOf(".", "astra-synth", "astra-synth/build"), crumbs.map { it.path })
    }

    @Test
    fun childrenAreDirectAndFoldersSortFirst() {
        fun entry(path: String, dir: Boolean = false) =
            WorkspaceEntry(path.substringAfterLast('/'), path, dir, 0L, 0.0)
        val entries = listOf(entry(".tmp", true), entry("app", true), entry("app/Z"), entry("app/a"),
            entry("app/src", true), entry("app/src/file"), entry("apps/file"), entry("app/Build", true))
        assertEquals(listOf("app"), workspaceChildren(".", entries).map { it.name })
        assertEquals(listOf("Build", "src", "a", "Z"), workspaceChildren("app", entries).map { it.name })
    }
}
