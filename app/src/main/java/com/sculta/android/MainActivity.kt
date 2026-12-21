package com.sculta.android

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.launch
import java.io.File

private const val DEFAULT_SCULTA_SCRIPT = """# Sculta Flange Example
flange = box(4, 2, 0.4)
  | mat("brushed_steel", color=(0.55, 0.68, 0.85), metallic=0.9, roughness=0.25)
  | cut(cyl(0.5, 1))
  | cut(cyl(0.25, 1), at=[(-1.4,-0.5,0), (-1.4,0.5,0), (1.4,-0.5,0), (1.4,0.5,0)])
section(flange, 0.0)
"""

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val incomingUri: Uri? = if (intent?.action == Intent.ACTION_VIEW) intent.data else null

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    ScultaStudioScreen(initialUri = incomingUri)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScultaStudioScreen(initialUri: Uri?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var editorState by remember { mutableStateOf(TextFieldValue(DEFAULT_SCULTA_SCRIPT)) }
    var currentFileUri by remember { mutableStateOf<Uri?>(null) }
    var currentFileName by remember { mutableStateOf("flange.sculta") }
    var strictMode by remember { mutableStateOf(true) }
    var isBuilding by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableIntStateOf(0) } // 0 = Editor, 1 = Preview & Export, 2 = Console
    var buildResult by remember { mutableStateOf<ScultaBuildResult?>(null) }
    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }

    fun queryDisplayName(uri: Uri): String {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) {
                return cursor.getString(idx)
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "untitled.sculta"
    }

    fun loadScultaUri(uri: Uri) {
        try {
            val content = context.contentResolver.openInputStream(uri)
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                ?: return
            editorState = TextFieldValue(content)
            currentFileUri = uri
            currentFileName = queryDisplayName(uri)
            Toast.makeText(context, "Opened $currentFileName", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(context, "Failed to open file: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    fun writeScultaUri(uri: Uri) {
        try {
            context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                out.write(editorState.text.toByteArray(Charsets.UTF_8))
            }
            currentFileUri = uri
            currentFileName = queryDisplayName(uri)
            Toast.makeText(context, "Saved $currentFileName", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(context, "Failed to save file: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    fun exportGlbToUri(uri: Uri, glbFile: File) {
        try {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                glbFile.inputStream().use { input -> input.copyTo(out) }
            }
            Toast.makeText(context, "Exported GLB successfully", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(context, "Export failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    fun shareGlb(glbFile: File) {
        val shareUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            glbFile
        )
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "model/gltf-binary"
            putExtra(Intent.EXTRA_STREAM, shareUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(shareIntent, "Share GLB Model"))
    }

    val openScultaLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { loadScultaUri(it) } }

    val saveScultaAsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri -> uri?.let { writeScultaUri(it) } }

    val saveGlbLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("model/gltf-binary")
    ) { uri ->
        val glb = buildResult?.glbFile
        if (uri != null && glb != null) {
            exportGlbToUri(uri, glb)
        }
    }

    LaunchedEffect(initialUri) {
        if (initialUri != null) loadScultaUri(initialUri)
    }

    fun insertSnippet(snippet: String, cursorOffset: Int = snippet.length) {
        val text = editorState.text
        val start = editorState.selection.min
        val end = editorState.selection.max
        val newText = text.substring(0, start) + snippet + text.substring(end)
        val newPos = start + cursorOffset
        editorState = TextFieldValue(newText, TextRange(newPos))
    }

    fun runBuild() {
        scope.launch {
            isBuilding = true
            val result = ScultaRunner.build(
                context = context,
                sourceCode = editorState.text,
                strict = strictMode,
                outputBaseName = currentFileName
            )
            buildResult = result
            previewBitmap = result.previewPngFile?.let { BitmapFactory.decodeFile(it.absolutePath) }
            isBuilding = false
            selectedTab = if (result.success) 1 else 2
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Sculta Studio", style = MaterialTheme.typography.titleMedium)
                        Text(
                            currentFileName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { openScultaLauncher.launch(arrayOf("*/*")) }) {
                        Icon(Icons.Default.FolderOpen, contentDescription = "Open .sculta")
                    }
                    IconButton(onClick = {
                        val uri = currentFileUri
                        if (uri != null) {
                            writeScultaUri(uri)
                        } else {
                            saveScultaAsLauncher.launch(currentFileName)
                        }
                    }) {
                        Icon(Icons.Default.Save, contentDescription = "Save .sculta")
                    }
                    IconButton(onClick = { saveScultaAsLauncher.launch(currentFileName) }) {
                        Icon(Icons.Default.SaveAs, contentDescription = "Save .sculta As")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Controls row: Strict mode + Compile to GLB button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(
                        checked = strictMode,
                        onCheckedChange = { strictMode = it }
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Strict", style = MaterialTheme.typography.labelLarge)
                }

                Button(
                    onClick = { runBuild() },
                    enabled = !isBuilding
                ) {
                    if (isBuilding) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Building...")
                    } else {
                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Build GLB")
                    }
                }
            }

            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("Editor") }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("GLB & Preview") }
                )
                Tab(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    text = {
                        val badge = if (buildResult?.success == false) " (!)" else ""
                        Text("Console$badge")
                    }
                )
            }

            when (selectedTab) {
                0 -> {
                    // Quick-insert symbol bar for comfortable mobile editing
                    val symbols = listOf(
                        "|" to (" | " to 3),
                        "()" to ("()" to 1),
                        "=" to (" = " to 3),
                        "," to (", " to 2),
                        "\"\"" to ("\"\"" to 1),
                        "[]" to ("[]" to 1),
                        "  " to ("  " to 2)
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        symbols.forEach { (label, action) ->
                            FilledTonalButton(
                                onClick = { insertSnippet(action.first, action.second) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                modifier = Modifier.height(34.dp)
                            ) {
                                Text(label, fontFamily = FontFamily.Monospace)
                            }
                        }
                    }

                    // Line-numbered monospace text editor
                    val vScroll = rememberScrollState()
                    val hScroll = rememberScrollState()
                    val lineCount = remember(editorState.text) {
                        maxOf(1, editorState.text.count { it == '\n' } + 1)
                    }
                    val editorTextStyle = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(vScroll)
                            .padding(8.dp)
                    ) {
                        // Line number gutter
                        Text(
                            text = (1..lineCount).joinToString("\n"),
                            style = editorTextStyle.copy(
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            ),
                            modifier = Modifier
                                .padding(end = 10.dp)
                                .widthIn(min = 28.dp)
                        )

                        BasicTextField(
                            value = editorState,
                            onValueChange = { editorState = it },
                            textStyle = editorTextStyle,
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(hScroll)
                                .defaultMinSize(minHeight = 400.dp)
                        )
                    }
                }

                1 -> {
                    // Preview & GLB Export tab
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        val res = buildResult
                        if (res == null) {
                            Text(
                                "Tap 'Build GLB' to compile your .sculta script.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else if (!res.success || res.glbFile == null) {
                            Text(
                                "Build failed (exit code ${res.exitCode}). Check the Console tab.",
                                color = MaterialTheme.colorScheme.error
                            )
                        } else {
                            val sizeKb = String.format("%.1f KB", res.glbFile.length() / 1024.0)
                            Text(
                                "Ready: ${res.glbFile.name} • $sizeKb • ${res.durationMs} ms",
                                style = MaterialTheme.typography.titleSmall
                            )

                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Button(onClick = {
                                    val defaultGlbName = currentFileName.substringBeforeLast(".") + ".glb"
                                    saveGlbLauncher.launch(defaultGlbName)
                                }) {
                                    Icon(Icons.Default.Download, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Save .glb")
                                }

                                OutlinedButton(onClick = { shareGlb(res.glbFile) }) {
                                    Icon(Icons.Default.Share, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Share .glb")
                                }
                            }

                            previewBitmap?.let { bmp ->
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = "Sculta 4-view studio render",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color(0xFF12161F))
                                )
                            }
                        }
                    }
                }

                2 -> {
                    // Console output tab
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp)
                    ) {
                        val logText = buildResult?.let {
                            "Exit code: ${it.exitCode} (${it.durationMs} ms)\n\n${it.log}"
                        } ?: "No build output yet."
                        Text(
                            text = logText,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            color = if (buildResult?.success == false) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                    }
                }
            }
        }
    }
}
