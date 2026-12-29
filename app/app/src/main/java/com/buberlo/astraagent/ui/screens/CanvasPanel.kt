package com.buberlo.astraagent.ui.screens

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.BitmapFactory
import android.widget.FrameLayout
import android.widget.Toast
import android.util.Base64
import android.webkit.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.buberlo.astraagent.data.HttpError
import com.buberlo.astraagent.data.WorkspaceFileContent
import com.buberlo.astraagent.ui.*
import com.buberlo.astraagent.ui.theme.AstraPalette
import com.buberlo.astraagent.viewmodel.AstraViewModel
import kotlinx.coroutines.*
import java.text.DateFormat
import java.util.Date

private enum class Mode { Preview, Code, Diff }

internal data class Versions(val current: WorkspaceFileContent, val previous: String?)

// Owned by the active chat. Collapse and picker changes preserve recent text snapshots.
internal class CanvasHistory {
    private val files = linkedMapOf<String, Versions>()

    fun observe(file: WorkspaceFileContent): Versions {
        if (file.isBinary) return Versions(file, null)
        val old = files.remove(file.path)
        val previous = file.previousContent?.takeUnless { it == file.content }
            ?: if (old?.current?.content == file.content) old.previous else old?.current?.content
        val versions = Versions(file, previous)
        files[file.path] = versions
        if (files.size > 4) files.remove(files.keys.first())
        return versions
    }
}

@Composable
internal fun CanvasPanel(
    vm: AstraViewModel,
    taskId: String?,
    artifacts: List<Artifact>,
    history: CanvasHistory,
    close: () -> Unit,
    openFiles: (String) -> Unit,
) {
    var selected by remember(artifacts.firstOrNull()) { mutableStateOf(artifacts.firstOrNull()) }
    var menu by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    val item = selected
    var loaded by remember(item?.path) { mutableIntStateOf(0) }
    var versions by remember(item?.path) { mutableStateOf<Versions?>(null) }
    var error by remember(item, reload) { mutableStateOf<String?>(null) }
    var mode by remember(item?.path) {
        mutableStateOf(if (item?.kind == ArtifactKind.Text) Mode.Code else Mode.Preview)
    }
    LaunchedEffect(item, reload) {
        if (item == null || taskId == null) return@LaunchedEffect
        try {
            val file = vm.readArtifact(item.path, taskId)
            versions = history.observe(file)
            loaded++
        } catch (e: Exception) {
            ensureActive()
            error = when ((e as? HttpError)?.code) {
                404 -> "Artifact unavailable. Check the file or update the daemon to 2.6.0."
                403 -> "This file is excluded from preview."
                400 -> "Preview requires UTF-8 text or a supported image up to 512 KiB."
                else -> "Could not load this file. Check the daemon and reload."
            }
        }
    }
    val context = LocalContext.current
    val current = versions?.current
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Canvas", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (item != null) {
                IconButton(onClick = { reload++ }) { Icon(Icons.Default.Refresh, "Reload") }
                IconButton(onClick = {
                    val text = if (current?.isBinary == false) current.content else item.path
                    runCatching { vm.termuxBridge.copyToClipboard(item.path, text) }.onFailure {
                        Toast.makeText(context, "Could not copy this file to the clipboard.", Toast.LENGTH_SHORT).show()
                    }
                }, enabled = current != null) {
                    Icon(Icons.Default.ContentCopy, if (current?.isBinary == true) "Copy path" else "Copy source")
                }
                IconButton(onClick = { openFiles(item.path) }) { Icon(Icons.Default.FolderOpen, "Open in Files") }
            }
            IconButton(onClick = close) { Icon(Icons.Default.Close, "Close canvas") }
        }
        if (item == null) {
            Text("Files the agent writes or edits in this chat will appear here.", color = AstraPalette.Secondary)
            return@Column
        }
        Box {
            OutlinedButton(onClick = { menu = true }, modifier = Modifier.fillMaxWidth()) {
                Text(item.path, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Default.ExpandMore, "Choose artifact")
            }
            DropdownMenu(menu, { menu = false }) {
                artifacts.forEach { artifact ->
                    DropdownMenuItem(text = {
                        Column {
                            Text(artifact.path, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(artifact.label(), style = MaterialTheme.typography.labelSmall)
                        }
                    }, onClick = { selected = artifact; menu = false })
                }
            }
        }
        Text(remember(item, current) { item.label(current?.mtime ?: item.modified) },
            Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.labelMedium, color = AstraPalette.Secondary)
        error?.let { Text(it, color = AstraPalette.Amber) }
        if (current == null) {
            if (error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        key(item.path, loaded) {
            if (current.isBinary) {
                ImagePreview(current.content)
            } else {
                val modes = if (item.kind == ArtifactKind.Text) listOf(Mode.Code, Mode.Diff) else Mode.entries
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    modes.forEachIndexed { index, choice ->
                        SegmentedButton(mode == choice, { mode = choice }, SegmentedButtonDefaults.itemShape(index, modes.size)) {
                            Text(choice.name)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                when (mode) {
                    Mode.Preview -> WebPreview(current.content, item.kind)
                    Mode.Code -> Source(current.content)
                    Mode.Diff -> {
                        val previous = versions?.previous
                        if (previous == null) Text("Diff appears after the next observed change.")
                        else {
                            val diff by produceState<String?>(null) {
                                value = withContext(Dispatchers.Default) { unifiedDiff(item.path, previous, current.content) }
                            }
                            diff?.let { Source(it, diff = true) } ?: LinearProgressIndicator()
                        }
                    }
                }
            }
        }
    }
}

private fun Artifact.label(time: Double = modified): String {
    if (time <= 0) return kind.name
    return "$kind · " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date((time * 1000).toLong()))
}

@Composable
private fun Source(source: String, diff: Boolean = false) {
    val lines by produceState<List<String>>(emptyList(), source) {
        value = withContext(Dispatchers.Default) { source.lines() }
    }
    Box(Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) {
        LazyColumn(Modifier.fillMaxHeight()) {
            items(lines.size) { i ->
                val line = lines[i]
                val color = when {
                    !diff -> AstraPalette.Primary
                    line.startsWith("+") -> AstraPalette.Accent
                    line.startsWith("-") -> AstraPalette.Amber
                    else -> AstraPalette.Secondary
                }
                // Bound text layout width even for minified, single-line files.
                val numbered = if (diff) line else "${(i + 1).toString().padStart(lines.size.toString().length)}  $line"
                Column {
                    numbered.chunked(2048).forEach { chunk ->
                        Text(chunk, fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall, color = color)
                    }
                }
            }
        }
    }
}

@Composable
private fun ImagePreview(content: String) {
    var failed by remember(content) { mutableStateOf(false) }
    val bitmap by produceState<android.graphics.Bitmap?>(null, content) {
        value = withContext(Dispatchers.Default) {
            val bytes = Base64.decode(content, Base64.DEFAULT)
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true; inSampleSize = 1 }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            options.inJustDecodeBounds = false
            while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 2048) options.inSampleSize *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        }
        failed = value == null
    }
    bitmap?.let { Image(it.asImageBitmap(), "Image preview", Modifier.fillMaxSize()) }
        ?: Text(if (failed) "Unable to decode this image." else "Loading image…")
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun WebPreview(content: String, kind: ArtifactKind) {
    var crashed by remember { mutableStateOf(false) }
    if (crashed) {
        Text("Preview stopped. Tap Reload to try again.", color = AstraPalette.Amber)
        return
    }
    val scripts = kind == ArtifactKind.HTML
    val document by produceState<String?>(null, content) {
        value = withContext(Dispatchers.Default) {
            val body = if (kind == ArtifactKind.Markdown) markdownHtml(content) else content
            val policy = "default-src 'none'; style-src 'unsafe-inline'; img-src data:; " +
                "base-uri 'none'; form-action 'none'; " + if (scripts) "script-src 'unsafe-inline'" else ""
            """<!doctype html><meta http-equiv="Content-Security-Policy" content="$policy">
               <meta name="viewport" content="width=device-width, initial-scale=1">
               <style>body{overflow-wrap:anywhere}svg,img{max-width:100%}pre{overflow:auto}</style>$body"""
        }
    }
    val html = document ?: return
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            val container = FrameLayout(context)
            val web = WebView(context).apply {
                settings.apply {
                    javaScriptEnabled = scripts
                    allowFileAccess = false
                    allowContentAccess = false
                    @Suppress("DEPRECATION")
                    allowFileAccessFromFileURLs = false
                    @Suppress("DEPRECATION")
                    allowUniversalAccessFromFileURLs = false
                    blockNetworkLoads = true
                    domStorageEnabled = false
                    setGeolocationEnabled(false)
                }
                webViewClient = object : WebViewClient() {
                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        container.removeView(view)
                        view.destroy()
                        crashed = true
                        return true
                    }

                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        val uri = request.url
                        if (request.isForMainFrame && request.hasGesture() && !request.isRedirect &&
                            uri.scheme in setOf("https", "http") && !uri.host.isNullOrBlank()
                        ) {
                            val link = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
                            try {
                                context.startActivity(Intent.createChooser(link, "Open link outside Canvas"))
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(context, "No browser available.", Toast.LENGTH_SHORT).show()
                            }
                        }
                        return true
                    }

                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                        WebResourceResponse("text/plain", "utf-8", null)
                }
                loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
            }
            container.apply { addView(web) }
        },
        onRelease = { container ->
            (container.getChildAt(0) as? WebView)?.let { web ->
                container.removeView(web)
                web.destroy()
            }
        },
    )
}
