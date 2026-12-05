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
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import org.json.JSONArray
import org.json.JSONObject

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
                if (course == null) Home(model) else ClassroomScreen(model, course)
                if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
                SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).padding(horizontal = 12.dp))
            }
        }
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
                TextButton(onClick = model::openSettings) { Text("设置") }
            }
            Spacer(Modifier.height(26.dp))
            Text("今天想学什么？", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(5.dp))
            Text("输入一个主题，或附上资料，开启多智能体课堂。", color = palette.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(18.dp))
            Surface(shape = CardShape, color = palette.surface, border = BorderStroke(1.dp, palette.outlineVariant), shadowElevation = 4.dp) {
                Column(Modifier.fillMaxWidth().padding(14.dp)) {
                    OutlinedTextField(model.title, { model.title = it.take(12_000) }, Modifier.fillMaxWidth(),
                        label = { Text("学习主题或要求") }, placeholder = { Text("例如，讲解光合作用，给初中生出两道练习题") },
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
                        }, enabled = !model.busy && model.attachments.size < ClassroomViewModel.MAX_ATTACHMENTS) { Text("＋ 添加资料") }
                        Button(onClick = model::generate, enabled = !model.busy && model.title.isNotBlank(),
                            shape = RoundedCornerShape(13.dp)) { Text("生成课堂  ↗") }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        FilterChip(model.review, { model.review = !model.review }, { Text("确认大纲") })
                        FilterChip(model.interactive, { model.interactive = !model.interactive }, { Text("互动实验") })
                    }
                }
            }
            if (model.title.isBlank()) {
                FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    listOf("费曼学习法", "光合作用", "排序算法").forEach { suggestion ->
                        SuggestionChip(onClick = { model.title = suggestion }, label = { Text(suggestion) })
                    }
                }
            }
            Spacer(Modifier.height(13.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("我的课程", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                if (model.server.isNotBlank()) TextButton(model::refresh, enabled = !model.busy) { Text("刷新") }
                else TextButton(model::openSettings) { Text("连接服务") }
            }
            Surface(Modifier.fillMaxWidth().clickable(enabled = !model.busy) { model.open(guide.id) },
                shape = CardShape, color = palette.primaryContainer) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(guide.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                            color = palette.onPrimaryContainer)
                        Text("内置入门课 · ${guide.scenes.size} 个场景 · 可离线学习",
                            style = MaterialTheme.typography.bodySmall, color = palette.onPrimaryContainer)
                    }
                    IconGlyph("▶", palette.onPrimaryContainer)
                }
            }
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
            model.cards.forEach { card ->
                Spacer(Modifier.height(8.dp))
                Surface(shape = CardShape, color = palette.surface, border = BorderStroke(1.dp, palette.outlineVariant)) {
                    Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).clickable(enabled = !model.busy) { model.open(card.id) }.padding(vertical = 13.dp)) {
                            Text(card.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                            Text("${card.count} 个场景" + if (card.cached) " · 已缓存课件" else "",
                                style = MaterialTheme.typography.bodySmall, color = palette.onSurfaceVariant)
                        }
                        Box {
                            TextButton(onClick = { selected = card }, enabled = !model.busy) { Text("管理") }
                            DropdownMenu(selected == card && !rename && !deleting, { selected = null }) {
                                DropdownMenuItem({ Text("重命名") }, { rename = true })
                                DropdownMenuItem({ Text("删除") }, { deleting = true })
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
    val card = selected
    if (card != null && rename) {
        var name by remember(card.id) { mutableStateOf(card.title) }
        AlertDialog(onDismissRequest = { selected = null; rename = false },
            title = { Text("重命名课程") },
            text = { OutlinedTextField(name, { name = it.take(120) }, label = { Text("课程名称") }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = { model.rename(card.id, name.trim()); selected = null; rename = false },
                    enabled = name.isNotBlank()) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { selected = null; rename = false }) { Text("取消") } })
    }
    if (card != null && deleting) {
        AlertDialog(onDismissRequest = { selected = null; deleting = false }, title = { Text("删除课程") },
            text = { Text("确定删除「${card.title}」及其场景？") },
            confirmButton = { TextButton(onClick = { model.delete(card.id); selected = null; deleting = false }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { selected = null; deleting = false }) { Text("取消") } })
    }
}

private fun List<Run>.distinctByDescendingId(current: Run?) = (listOfNotNull(current) + this).distinctBy { it.id }

@Composable
internal fun IconGlyph(glyph: String, color: Color = MaterialTheme.colorScheme.primary) {
    Text(glyph, color = color, fontWeight = FontWeight.Bold, fontSize = 17.sp)
}

@Composable
private fun SettingsDialog(model: ClassroomViewModel) {
    var address by remember { mutableStateOf(model.server) }
    var code by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!model.busy) model.settings = false },
        title = { Text("设置") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("服务连接", fontWeight = FontWeight.SemiBold)
                OutlinedTextField(address, { address = it }, label = { Text("OpenMAIC 服务地址") },
                    placeholder = { Text("http://10.0.2.2:3000") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(code, { code = it }, label = { Text("访问码（如服务启用）") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth())
                if (model.server.isNotBlank()) Text("当前 · ${model.server}", style = MaterialTheme.typography.bodySmall)
                if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (model.connectionError.isNotBlank()) Text(model.connectionError, color = MaterialTheme.colorScheme.error)
                HorizontalDivider()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("深色外观", Modifier.weight(1f))
                    Switch(model.dark, { model.toggleDark() })
                }
            }
        },
        confirmButton = {
            Button({ model.connect(address, code) }, enabled = address.isNotBlank() && !model.busy) { Text("连接") }
        },
        dismissButton = { TextButton({ model.settings = false }, enabled = !model.busy) { Text("关闭") } },
    )
}

@Composable
private fun RunDialog(model: ClassroomViewModel, value: Run) {
    val outlines = value.outline?.items("outlines").orEmpty()
    var names by remember(value.id, value.outline?.optInt("revision")) {
        mutableStateOf(outlines.map { it.str("title") })
    }
    var discard by remember(value.id) { mutableStateOf(false) }
    val waiting = value.state == "awaiting_outline_confirmation"
    AlertDialog(
        onDismissRequest = { model.showRun = false },
        title = { Text(value.status) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text(value.title, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (value.total > 0) {
                    LinearProgressIndicator(progress = { (value.count.toFloat() / value.total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth())
                    Text("已完成 ${value.count} / ${value.total} 个场景", style = MaterialTheme.typography.bodySmall)
                } else if (value.state in listOf("preparing", "outlining")) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                if (value.error.isNotBlank()) Text(value.error, color = MaterialTheme.colorScheme.error)
                if (model.runActionError.isNotBlank()) Text(model.runActionError, color = MaterialTheme.colorScheme.error)
                if (waiting) {
                    Text("可修改场景标题，确认后服务端继续生成。", style = MaterialTheme.typography.bodySmall)
                    outlines.forEachIndexed { index, scene ->
                        OutlinedTextField(names.getOrElse(index) { "" },
                            { updated -> names = names.mapIndexed { i, name -> if (i == index) updated.take(180) else name } },
                            label = { Text("${index + 1} · ${kindLabel(scene.str("type"))}") },
                            singleLine = true, modifier = Modifier.fillMaxWidth())
                    }
                } else {
                    outlines.forEachIndexed { index, scene ->
                        Text("${index + 1}. ${scene.str("title")}", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (value.stageId.isNotBlank() && value.count > 0 && value.state != "completed") {
                    OutlinedButton(onClick = { model.open(value.stageId) }, enabled = !model.busy) { Text("先学已生成内容") }
                }
                if (value.stageId.isBlank() && value.state !in listOf("ended", "completed")) {
                    TextButton(onClick = { discard = true }, enabled = !model.busy) { Text("取消生成") }
                }
            }
        },
        confirmButton = {
            when {
                waiting -> Button(enabled = !model.busy && names.isNotEmpty() && names.none(String::isBlank), onClick = {
                    val changed = names != outlines.map { it.str("title") }
                    val edits = if (changed) JSONArray(outlines.mapIndexed { i, item ->
                        JSONObject(item.toString()).put("title", names[i].trim())
                    }) else null
                    model.confirm(edits)
                }) { Text("确认并生成") }
                value.state == "paused" -> Button(model::retry, enabled = !model.busy) { Text("重试") }
                value.stageId.isNotBlank() && value.state == "completed" ->
                    Button({ model.open(value.stageId) }, enabled = !model.busy) { Text("进入课堂") }
            }
        },
        dismissButton = { TextButton({ model.showRun = false }) { Text("返回") } },
    )
    if (discard) {
        AlertDialog(onDismissRequest = { discard = false }, title = { Text("取消本次生成？") },
            confirmButton = { TextButton({ discard = false; model.discard() }) { Text("取消生成") } },
            dismissButton = { TextButton({ discard = false }) { Text("继续等待") } })
    }
}
