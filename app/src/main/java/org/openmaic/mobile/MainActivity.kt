package org.openmaic.mobile

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val model: ClassroomViewModel = viewModel()
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !model.dark
                    isAppearanceLightNavigationBars = !model.dark
                }
            }
            OpenMaic(model)
        }
    }
}

internal val Violet = Color(0xff6c42dc)
private val Light = lightColorScheme(
    primary = Violet, onPrimary = Color.White, primaryContainer = Color(0xffeee8ff),
    onPrimaryContainer = Color(0xff4a2aad), background = Color(0xfff6f7fc),
    onBackground = Color(0xff1c2035), surface = Color.White, onSurface = Color(0xff20243a),
    surfaceVariant = Color(0xffeff0f8), onSurfaceVariant = Color(0xff545c76),
    outline = Color(0xff747b93), outlineVariant = Color(0xffe1e3ef),
)
private val Dark = darkColorScheme(
    primary = Color(0xffc6b4ff), onPrimary = Color(0xff322064), primaryContainer = Color(0xff3b2b70),
    onPrimaryContainer = Color(0xffe9e0ff), background = Color(0xff141622), onBackground = Color(0xffedf0f9),
    surface = Color(0xff1b1d2e), onSurface = Color(0xffeef0fb), surfaceVariant = Color(0xff25273b),
    onSurfaceVariant = Color(0xffbcc3db), outline = Color(0xffa1a8c0), outlineVariant = Color(0xff363951),
)
internal val CardShape = RoundedCornerShape(22.dp)

@Composable
private fun OpenMaic(model: ClassroomViewModel) {
    InterfaceLanguage(model.englishSettings) { AppContent(model) }
}

@Composable
private fun AppContent(model: ClassroomViewModel) {
    MaterialTheme(colorScheme = if (model.dark) Dark else Light) {
        val snack = remember { SnackbarHostState() }
        LaunchedEffect(model.notice) {
            if (model.notice.isNotBlank()) {
                snack.currentSnackbarData?.dismiss()
                snack.showSnackbar(model.notice)
                model.notice = ""
            }
        }
        BackHandler(model.course != null || model.showRun || model.settings) {
            when {
                model.settings -> model.settings = false
                model.showRun -> model.showRun = false
                model.boardOpen -> model.changeBoard(false)
                model.tab != "课堂" -> model.tab = "课堂"
                else -> model.close()
            }
        }
        Surface(color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                val course = model.course
                val editor = model.editor
                when {
                    editor != null -> EditorScreen(model, editor)
                    course != null -> ClassroomScreen(model, course)
                    else -> Home(model)
                }
                if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
                SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).padding(horizontal = 12.dp))
            }
        }
        if (model.showExport) model.course?.let { ExportDialog(model, it) }
        model.workspace?.let { WorkspaceDialog(model, it) }
        if (model.settings) SettingsDialog(model)
        if (model.showRun) model.run?.let { RunDialog(model, it) }
    }
}

@Composable
private fun Home(model: ClassroomViewModel) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        model.uploadAll(uris)
    }
    val guide = remember { model.repo.guideCourse() }
    val palette = MaterialTheme.colorScheme
    var selected by remember { mutableStateOf<CourseCard?>(null) }
    var rename by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(palette.surfaceVariant, palette.background, palette.background)))) {
        Column(Modifier.align(Alignment.TopCenter).widthIn(max = 830.dp).fillMaxWidth()
            .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(R.drawable.maic_mark), null, Modifier.size(36.dp))
                Spacer(Modifier.width(8.dp))
                Text("OpenMAIC", fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton({ model.openMaterials() }, enabled = !model.busy) { Text(uiText(R.string.ui_library)) }
                TextButton(onClick = model::openSettings) { Text(uiText(R.string.ui_settings)) }
                model.materials?.let { MaterialsDialog(model, it) }
            }
            Spacer(Modifier.height(26.dp))
            Text(uiText(R.string.ui_what_will_you_learn_today), style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(5.dp))
            Text(uiText(R.string.ui_enter_a_topic_or_attach_materials_to_start_a), color = palette.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(18.dp))
            Surface(shape = CardShape, color = palette.surface, border = BorderStroke(1.dp, palette.outlineVariant), shadowElevation = 4.dp) {
                Column(Modifier.fillMaxWidth().padding(14.dp)) {
                    OutlinedTextField(model.title, { model.title = it.take(12_000) }, Modifier.fillMaxWidth(),
                        label = { Text(uiText(R.string.ui_topic_or_instructions)) }, placeholder = { Text(uiText(R.string.ui_explain_photosynthesis_and_add_two_practice_q)) },
                        minLines = 2, maxLines = 5, shape = RoundedCornerShape(14.dp))
                    if (model.attachments.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            model.attachments.forEach { file ->
                                InputChip(selected = true, onClick = { model.remove(file) }, enabled = !model.busy,
                                    label = { Text(file.name.take(28) + " ×", maxLines = 1) })
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = {
                            if (model.server.isBlank()) model.openSettings() else picker.launch(arrayOf("*/*"))
                        }, enabled = !model.busy && model.attachments.size < ClassroomViewModel.MAX_ATTACHMENTS) { Text(uiText(R.string.ui_add_files)) }
                        Button(onClick = model::generate, enabled = !model.busy && model.title.isNotBlank(),
                            shape = RoundedCornerShape(13.dp)) { Text(uiText(R.string.ui_create_class)) }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        FilterChip(model.review, { model.review = !model.review }, { Text(uiText(R.string.ui_review_outline)) })
                        FilterChip(model.interactive, { model.interactive = !model.interactive }, { Text(uiText(R.string.ui_interactive_lab)) })
                    }
                }
            }
            if (model.title.isBlank()) {
                FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    listOf(uiText(R.string.ui_feynman_method), uiText(R.string.ui_photosynthesis), uiText(R.string.ui_sorting)).forEach { suggestion ->
                        SuggestionChip(onClick = { model.title = suggestion }, label = { Text(suggestion) })
                    }
                }
            }
            Spacer(Modifier.height(13.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(uiText(R.string.ui_courses_alt), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                ImportButton(model)
                if (model.server.isNotBlank()) TextButton(model::refresh, enabled = !model.busy) { Text(uiText(R.string.ui_refresh)) }
                else TextButton(model::openSettings) { Text(uiText(R.string.ui_connect)) }
            }
            Surface(Modifier.fillMaxWidth().clickable(enabled = !model.busy) { model.open(guide.id) },
                shape = CardShape, color = palette.primaryContainer) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(guide.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                            color = palette.onPrimaryContainer)
                        Text(uiCount(R.plurals.ui_offline_guide_1_d_scenes, guide.scenes.size, guide.scenes.size),
                            style = MaterialTheme.typography.bodySmall, color = palette.onPrimaryContainer)
                    }
                    IconGlyph("▶", palette.onPrimaryContainer)
                }
            }
            LocalCourses(model)
            val activeRuns = (model.runs + listOfNotNull(model.run)).distinctByDescendingId(model.run)
            activeRuns.filterNot { it.state in listOf("completed", "ended") }.forEach { run ->
                Spacer(Modifier.height(8.dp))
                Surface(Modifier.fillMaxWidth().clickable { model.selectRun(run) }, shape = CardShape,
                    color = palette.surface, border = BorderStroke(1.dp, palette.outlineVariant)) {
                    Column(Modifier.padding(14.dp)) {
                        Text(run.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                        Text(run.status, color = palette.primary, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (model.server.isNotBlank()) LibraryControls(model)
            val query = model.search.trim()
            val visible = model.cards.filter { it.matches(model.folderFilter, query) }
            if (visible.isEmpty() && (query.isNotEmpty() || model.folderFilter != null)) {
                Text(if (query.isEmpty()) uiText(R.string.ui_no_courses_yet) else uiText(R.string.ui_no_matching_courses),
                    Modifier.padding(vertical = 12.dp), color = palette.onSurfaceVariant)
            }
            visible.forEach { card ->
                Spacer(Modifier.height(8.dp))
                Surface(shape = CardShape, color = palette.surface, border = BorderStroke(1.dp, palette.outlineVariant)) {
                    Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).clickable(enabled = !model.busy) { model.open(card.id) }.padding(vertical = 13.dp)) {
                            Text(card.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                            Text(uiCount(R.plurals.ui_1_d_scenes, card.count, card.count) + if (card.cached) uiText(R.string.ui_cached) else "",
                                style = MaterialTheme.typography.bodySmall, color = palette.onSurfaceVariant)
                        }
                        Box {
                            TextButton(onClick = { selected = card }, enabled = !model.busy) { Text(uiText(R.string.ui_manage)) }
                            DropdownMenu(selected == card && !rename && !deleting, { selected = null }) {
                                DropdownMenuItem({ Text(uiText(R.string.ui_edit_course)) }, {
                                    selected = null
                                    model.editCourse(card.id)
                                })
                                DropdownMenuItem({ Text(uiText(R.string.ui_workspace)) }, {
                                    selected = null
                                    model.openWorkspace(card)
                                })
                                if (!model.folders.isNullOrEmpty()) {
                                    DropdownMenuItem({ Text(uiText(R.string.ui_move_to_folder)) }, {
                                        selected = null
                                        model.showFolderDialog(FolderDialog.Move(card))
                                    })
                                }
                                DropdownMenuItem({ Text(uiText(R.string.ui_rename)) }, { rename = true })
                                DropdownMenuItem({ Text(uiText(R.string.ui_delete)) }, { deleting = true })
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
    model.folderDialog?.let { FolderPrompt(model, it) }
    val card = selected
    if (card != null && rename) {
        var name by remember(card.id) { mutableStateOf(card.title) }
        AlertDialog(onDismissRequest = { selected = null; rename = false },
            title = { Text(uiText(R.string.ui_rename_course)) },
            text = { OutlinedTextField(name, { name = it.take(120) }, label = { Text(uiText(R.string.ui_course_name)) }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = { model.rename(card.id, name.trim()); selected = null; rename = false },
                    enabled = name.isNotBlank()) { Text(uiText(R.string.ui_save)) }
            },
            dismissButton = { TextButton(onClick = { selected = null; rename = false }) { Text(uiText(R.string.ui_cancel)) } })
    }
    if (card != null && deleting) {
        AlertDialog(onDismissRequest = { selected = null; deleting = false }, title = { Text(uiText(R.string.ui_delete_course)) },
            text = { Text(uiText(R.string.ui_delete_1_s_and_its_scenes, card.title)) },
            confirmButton = { TextButton(onClick = { model.delete(card.id); selected = null; deleting = false }) { Text(uiText(R.string.ui_delete)) } },
            dismissButton = { TextButton(onClick = { selected = null; deleting = false }) { Text(uiText(R.string.ui_cancel)) } })
    }
}

private fun List<Run>.distinctByDescendingId(current: Run?) = (listOfNotNull(current) + this).distinctBy { it.id }

@Composable
internal fun IconGlyph(glyph: String, color: Color = MaterialTheme.colorScheme.primary) {
    Text(glyph, color = color, fontWeight = FontWeight.Bold, fontSize = 17.sp)
}

@Composable
private fun RunDialog(model: ClassroomViewModel, value: Run) {
    val outlines = value.outline?.items("outlines").orEmpty()
    var discard by remember(value.id) { mutableStateOf(false) }
    val waiting = value.state == "awaiting_outline_confirmation"
    val draft = if (waiting) model.outlineFor(value) else null
    AlertDialog(
        onDismissRequest = { model.showRun = false },
        title = { Text(value.status) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text(value.title, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (value.total > 0) {
                    LinearProgressIndicator(progress = { (value.count.toFloat() / value.total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth())
                    Text(uiCount(R.plurals.ui_1_d_2_d_scenes_complete, value.total, value.count, value.total), style = MaterialTheme.typography.bodySmall)
                } else if (value.state in listOf("preparing", "outlining")) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                if (value.error.isNotBlank()) Text(value.error, color = MaterialTheme.colorScheme.error)
                if (model.runActionError.isNotBlank()) Text(model.runActionError, color = MaterialTheme.colorScheme.error)
                if (draft != null) {
                    OutlineControls(draft, !model.busy)
                } else {
                    outlines.forEachIndexed { index, scene ->
                        Text("${index + 1}. ${scene.str("title")}", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (value.stageId.isNotBlank() && value.count > 0 && value.state != "completed") {
                    OutlinedButton(onClick = { model.open(value.stageId) }, enabled = !model.busy) { Text(uiText(R.string.ui_open_available_scenes)) }
                }
                if (value.stageId.isBlank() && value.state !in listOf("ended", "completed")) {
                    TextButton(onClick = { discard = true }, enabled = !model.busy) { Text(uiText(R.string.ui_cancel_generation)) }
                }
            }
        },
        confirmButton = {
            when {
                draft != null -> Button(enabled = !model.busy && draft.valid,
                    onClick = { model.confirm(draft) }) { Text(uiText(R.string.ui_confirm_and_create)) }
                value.state == "paused" -> Button(model::retry, enabled = !model.busy) { Text(uiText(R.string.ui_retry)) }
                value.stageId.isNotBlank() && value.state == "completed" ->
                    Button({ model.open(value.stageId) }, enabled = !model.busy) { Text(uiText(R.string.ui_enter_class)) }
            }
        },
        dismissButton = { TextButton({ model.showRun = false }) { Text(uiText(R.string.ui_back)) } },
    )
    if (discard) {
        AlertDialog(onDismissRequest = { discard = false }, title = { Text(uiText(R.string.ui_cancel_generation_alt)) },
            confirmButton = { TextButton({ discard = false; model.discard() }) { Text(uiText(R.string.ui_cancel_generation)) } },
            dismissButton = { TextButton({ discard = false }) { Text(uiText(R.string.ui_keep_waiting)) } })
    }
}
