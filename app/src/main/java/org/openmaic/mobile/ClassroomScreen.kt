package org.openmaic.mobile

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun ClassroomScreen(model: ClassroomViewModel, course: Course) {
    val context = LocalContext.current
    val audio = remember { Narration(context, model.repo) }
    DisposableEffect(audio) { onDispose { audio.close() } }
    val scope = rememberCoroutineScope()
    val scene = course.scenes.getOrNull(model.page)
    val actions = remember(scene) { scene?.items("actions").orEmpty() }
    var playing by remember(course.id, scene?.str("id")) { mutableStateOf(false) }
    var cursor by rememberSaveable(course.server, course.id, scene?.str("id")) { mutableIntStateOf(0) }
    var subtitle by rememberSaveable(course.server, course.id, scene?.str("id")) { mutableStateOf("") }
    var inlineEffect by remember(course.id, scene?.str("id")) { mutableStateOf<JSONObject?>(null) }
    var immersive by remember(course.id) { mutableStateOf(false) }
    var audioIssue by remember { mutableStateOf(false) }
    var replyAudio by remember { mutableStateOf<Job?>(null) }
    val lifecycle = (context as? MainActivity)?.lifecycle
    DisposableEffect(lifecycle, course.id, scene?.str("id")) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                playing = false
                replyAudio?.cancel()
            }
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    LaunchedEffect(scene?.str("id"), model.completed) { replyAudio?.cancel() }
    LaunchedEffect(model.showExport) {
        if (model.showExport) {
            playing = false
            replyAudio?.cancel()
        }
    }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let(model::editDraft)
        }
    }
    BackHandler(immersive && !model.boardOpen) { immersive = false }
    LaunchedEffect(playing, course.id, scene?.str("id"), model.speed, model.mute, model.completed) {
        if (!playing || model.completed) return@LaunchedEffect
        while (cursor < actions.size) {
            val action = actions[cursor]
            when (action.str("type")) {
                "speech" -> {
                    subtitle = action.str("text")
                    if (model.mute || !audio.play(course, action, model.speed, model.voice)) {
                        if (!model.mute && !audioIssue) {
                            model.notice = "没有可用的朗读音频，已显示讲解字幕"
                            audioIssue = true
                        }
                        delay((subtitle.length * 90L / model.speed).toLong().coerceIn(700L, 10_000L))
                    }
                }
                "spotlight", "play_video" -> inlineEffect = action
                "laser", "widget_highlight", "widget_setState", "widget_annotation", "widget_reveal" -> {
                    inlineEffect = action
                    delay(350)
                }
                "discussion" -> {
                    model.tab = "讨论"
                    model.ask(action.str("topic", "请讨论当前内容"), discussion = true, trigger = action)
                    cursor++
                    playing = false
                    return@LaunchedEffect
                }
                else -> model.applyAction(action)
            }
            cursor++
        }
        inlineEffect = null
        playing = false
    }
    val togglePlayback = {
        replyAudio?.cancel()
        if (cursor >= actions.size) {
            cursor = 0
            subtitle = ""
            inlineEffect = null
        }
        playing = !playing
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 690.dp
        Column(Modifier.fillMaxSize()) {
            if (!immersive) ClassroomHeader(model, course) { immersive = true }
            if (immersive) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(scene?.str("title") ?: course.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton({ immersive = false }) { Text(uiText(R.string.ui_exit_focus)) }
                }
            }
            if (!immersive) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("课堂", "笔记", "讨论", "目录").forEach { name ->
                        FilterChip(model.tab == name, { model.tab = name }, { Text(uiText(when (name) {
                            "课堂" -> R.string.ui_class
                            "笔记" -> R.string.ui_notes
                            "讨论" -> R.string.ui_chat
                            else -> R.string.ui_index
                        }), maxLines = 1) },
                            modifier = Modifier.weight(1f))
                    }
                }
            }
            Row(Modifier.weight(1f).fillMaxWidth().padding(horizontal = if (wide) 20.dp else 14.dp)) {
                val showPlayer = model.tab == "课堂" || wide || immersive
                if (showPlayer) {
                    Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())
                        .padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        when {
                            model.completed -> CompletionCard(model, course)
                            scene == null -> {
                                Surface(shape = CardShape, color = MaterialTheme.colorScheme.surface) {
                                    Column(Modifier.fillMaxWidth().padding(18.dp)) {
                                        Text(uiText(R.string.ui_preparing_the_classroom))
                                        TextButton(model::reloadCourse, enabled = !model.busy) { Text(uiText(R.string.ui_refresh_scenes)) }
                                    }
                                }
                            }
                            else -> {
                                SceneHeading(model, scene, course)
                                when (scene.str("type")) {
                                    "slide", "interactive" -> SceneContent(scene, course, model.repo, model.remoteEffect ?: inlineEffect) {
                                        model.notice = it
                                    }
                                    "quiz" -> QuizContent(course, scene, model)
                                    "pbl" -> PblPreview(course, scene, model)
                                    else -> Text(uiText(R.string.ui_this_scene_format_is_unavailable))
                                }
                                if (actions.isNotEmpty()) {
                                    PlaybackControls(playing, cursor, actions.size, model, togglePlayback) {
                                        cursor = 0
                                        subtitle = ""
                                        inlineEffect = null
                                        playing = false
                                    }
                                }
                                if (subtitle.isNotBlank() && scene.str("type") != "quiz") {
                                    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant) {
                                        Text(subtitle, Modifier.padding(11.dp), style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                                if (!immersive) Participants(model.participants(course))
                            }
                        }
                    }
                }
                if (!immersive && model.tab != "课堂") {
                    if (wide) Spacer(Modifier.width(14.dp))
                    val panel = if (wide) Modifier.widthIn(min = 300.dp, max = 365.dp).weight(.66f) else Modifier.weight(1f)
                    Column(panel.fillMaxHeight()) {
                        when (model.tab) {
                            "笔记" -> Notes(model)
                            "讨论" -> Discussion(model, course, {
                                try {
                                    mic.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
                                        putExtra(RecognizerIntent.EXTRA_PROMPT, "说出你想问的问题")
                                    })
                                } catch (_: ActivityNotFoundException) {
                                    model.notice = "这台设备没有可用的语音识别服务"
                                }
                            }) { message ->
                                replyAudio?.cancel()
                                replyAudio = scope.launch {
                                    playing = false
                                    if (!audio.play(course, obj("text" to message), model.speed, model.voice)) model.notice = "设备语音朗读不可用"
                                }
                            }
                            "目录" -> Contents(model, course)
                        }
                    }
                }
            }
            if ((model.tab == "课堂" || wide || immersive) && !model.completed && scene != null) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { model.goTo(model.page - 1) }, enabled = model.page > 0, modifier = Modifier.weight(1f)) {
                        Text(uiText(R.string.ui_previous))
                    }
                    Text("${model.page + 1} / ${course.scenes.size}", style = MaterialTheme.typography.labelMedium)
                    Button(onClick = { if (!course.finished && model.page == course.scenes.lastIndex) model.reloadCourse()
                        else model.goTo(model.page + 1) }, modifier = Modifier.weight(1f)) {
                        Text(if (model.page != course.scenes.lastIndex) uiText(R.string.ui_next_alt) else if (course.finished) uiText(R.string.ui_finish) else uiText(R.string.ui_refresh_scenes))
                    }
                }
            }
        }
    }
    if (model.boardOpen) WhiteboardDialog(model, course)
}

@Composable
private fun ClassroomHeader(model: ClassroomViewModel, course: Course, immersive: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        TextButton(model::close) { Text(uiText(R.string.ui_courses)) }
        Text(course.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
        TextButton({ model.showExport = true }, enabled = course.scenes.isNotEmpty() && !model.busy) { Text(uiText(R.string.ui_export)) }
        TextButton({ model.changeBoard(true) }) { Text(uiText(R.string.ui_board)) }
        TextButton(immersive) { Text(uiText(R.string.ui_focus)) }
    }
}

@Composable
private fun SceneHeading(model: ClassroomViewModel, scene: JSONObject, course: Course) {
    Column(Modifier.fillMaxWidth().padding(top = 7.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("${kindLabel(scene.str("type"))} · ${model.page + 1}/${course.scenes.size}",
            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
        Text(scene.str("title", "课堂场景"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun PlaybackControls(playing: Boolean, cursor: Int, total: Int, model: ClassroomViewModel,
    toggle: () -> Unit, replay: () -> Unit) {
    var speedMenu by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(15.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(toggle) { Text(if (playing) uiText(R.string.ui_pause) else uiText(R.string.ui_play)) }
            TextButton(onClick = replay, enabled = playing || cursor > 0) { Text(uiText(R.string.ui_reset)) }
            Spacer(Modifier.weight(1f))
            Box {
                TextButton({ speedMenu = true }) { Text("${model.speed}×") }
                DropdownMenu(speedMenu, { speedMenu = false }) {
                    playbackRates.forEach { speed ->
                        DropdownMenuItem({ Text("${speed}×") }, { model.speed = speed; speedMenu = false })
                    }
                }
            }
            TextButton({ model.mute = !model.mute }) { Text(if (model.mute) uiText(R.string.ui_unmute) else uiText(R.string.ui_mute)) }
        }
    }
    if (cursor in 1 until total) LinearProgressIndicator(progress = { cursor.toFloat() / total }, Modifier.fillMaxWidth())
}

@Composable
private fun Participants(agents: List<JSONObject>) {
    val roles = agents.map { it.str("name") to it.str("role") }
        .ifEmpty { listOf("AI 老师" to "teacher", "AI 同学" to "student", "AI 助教" to "assistant") }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        roles.forEachIndexed { index, (name, role) ->
            val image = if (role == "teacher") R.drawable.teacher else if (index % 2 == 0) R.drawable.thinker else R.drawable.curious
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Row(Modifier.padding(start = 5.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Image(painterResource(image), null, Modifier.size(25.dp).clip(CircleShape))
                    Spacer(Modifier.width(5.dp))
                    Text(name, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun Notes(model: ClassroomViewModel) {
    Column(Modifier.fillMaxSize().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(uiText(R.string.ui_class_notes), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        OutlinedTextField(model.notes, { model.editNotes(it.take(40_000)) }, Modifier.fillMaxWidth().weight(1f),
            placeholder = { Text(uiText(R.string.ui_write_down_ideas_questions_or_plans)) }, shape = CardShape)
        StudySync(model)
        Text(uiText(R.string.ui_saved_automatically_on_this_device), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Discussion(model: ClassroomViewModel, course: Course, speak: () -> Unit, read: (String) -> Unit) {
    val state = rememberLazyListState()
    LaunchedEffect(model.chat.lastOrNull()?.text, model.chat.size) {
        if (model.chat.isNotEmpty()) state.scrollToItem(model.chat.lastIndex)
    }
    Column(Modifier.fillMaxSize().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(uiText(R.string.ui_discussion), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        if (model.chat.isEmpty()) {
            Surface(Modifier.weight(1f).fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceVariant, shape = CardShape) {
                Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(uiText(R.string.ui_ask_a_teacher_or_classmate), fontWeight = FontWeight.SemiBold)
                    Text(uiText(R.string.ui_ask_about_this_scene_or_invite_the_class_to_d),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = state, verticalArrangement = Arrangement.spacedBy(7.dp)) {
                items(model.chat, key = { it.id }) { line ->
                    val user = line.role == "user"
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (user) Alignment.End else Alignment.Start) {
                        Surface(shape = RoundedCornerShape(15.dp),
                            color = if (user) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface) {
                            Column(Modifier.padding(11.dp)) {
                                Text(line.name, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                                Text(line.text.ifBlank { "…" }, style = MaterialTheme.typography.bodyMedium)
                                if (!user && line.text.isNotBlank()) TextButton({ read(line.text) }, contentPadding = PaddingValues(0.dp)) { Text(uiText(R.string.ui_read_aloud)) }
                            }
                        }
                    }
                }
            }
        }
        if (model.asking) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (model.cue.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                model.cue.forEach { option ->
                    SuggestionChip({ model.ask(option) }, { Text(option) }, enabled = !model.asking)
                }
            }
        }
        OutlinedTextField(model.draft, { model.editDraft(it.take(6_000)) }, Modifier.fillMaxWidth(),
            placeholder = { Text(uiText(R.string.ui_ask_about_this_class)) }, maxLines = 3, shape = RoundedCornerShape(15.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(speak, enabled = !model.asking) { Text(uiText(R.string.ui_voice)) }
            TextButton({ model.ask(discussion = true) }, enabled = model.draft.isNotBlank() && !model.asking) { Text(uiText(R.string.ui_discuss)) }
            Spacer(Modifier.weight(1f))
            if (model.asking) OutlinedButton(model::stopChat) { Text(uiText(R.string.ui_stop)) }
            else Button(onClick = { model.ask() }, enabled = model.draft.isNotBlank()) { Text(uiText(R.string.ui_send)) }
        }
        if (course.server.isBlank() && model.server.isBlank()) {
            Text(uiText(R.string.ui_connect_to_openmaic_for_live_questions), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Contents(model: ClassroomViewModel, course: Course) {
    LazyColumn(Modifier.fillMaxSize().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        item { Text(uiText(R.string.ui_contents), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
        items(course.scenes.size) { index ->
            val item = course.scenes[index]
            Surface(Modifier.fillMaxWidth().clickable { model.goTo(index) }, shape = RoundedCornerShape(14.dp),
                color = if (index == model.page) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${index + 1}", color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(28.dp))
                    Text(item.str("title"), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text(kindLabel(item.str("type")), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        if (!course.finished) item { TextButton(model::reloadCourse) { Text(uiText(R.string.ui_refresh_scenes)) } }
    }
}

@Composable
private fun CompletionCard(model: ClassroomViewModel, course: Course) {
    val quizzes = course.scenes.filter { it.str("type") == "quiz" }
    val attempts = quizzes.map { model.quizAttempt(course, it.str("id")) }
    val results = attempts.flatMap { it.results.objects() }
    val points = results.filterNot { it.isNull("earned") }.sumOf { it.optInt("earned") }
    val possible = quizzes.flatMap { it.optJSONObject("content")?.items("questions").orEmpty() }
        .sumOf { it.optInt("points", 1).coerceAtLeast(1) }
    Surface(shape = CardShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(uiText(R.string.ui_class_complete), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text(course.title, style = MaterialTheme.typography.titleMedium)
            Text(uiCount(R.plurals.ui_viewed_1_d_scenes, course.scenes.size, course.scenes.size))
            if (possible > 0) Text(when {
                attempts.any { it.submitting } -> "测验正在评分"
                results.isEmpty() -> "测验尚未提交"
                else -> "已评分 ${points} / ${possible} 分"
            })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ model.goTo(0) }) { Text(uiText(R.string.ui_review)) }
                Button(model::close) { Text(uiText(R.string.ui_back_to_library)) }
            }
        }
    }
}

@Composable
private fun PblPreview(course: Course, scene: JSONObject, model: ClassroomViewModel) {
    val content = scene.optJSONObject("content") ?: JSONObject()
    val modern = content.optJSONObject("projectV3") != null
    val legacy = content.optJSONObject("projectV2")
    val project = legacy ?: content.optJSONObject("project") ?: content.optJSONObject("projectConfig") ?: content
    Surface(shape = CardShape, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(project.str("title", scene.str("title")), fontWeight = FontWeight.Bold)
            project.str("description", project.str("brief")).takeIf(String::isNotBlank)?.let { Text(it) }
            project.items("milestones").forEach { Text("• " + it.str("title", it.str("name"))) }
            if (!course.guide && (modern || legacy != null)) {
                Text(if (modern) uiText(R.string.ui_progress_saved_on_the_server) else uiText(R.string.ui_legacy_project_progress_saved_locally))
                Button({ model.openProject(course, scene) }, enabled = !model.busy) { Text(uiText(R.string.ui_open_project)) }
            }
            model.project?.takeIf { it.course === course && it.scene == scene.str("id") }?.let {
                ProjectDialog(model, it)
            }
        }
    }
}

@Composable
private fun QuizContent(course: Course, scene: JSONObject, model: ClassroomViewModel) {
    val id = scene.str("id")
    val questions = scene.optJSONObject("content")?.items("questions").orEmpty()
    val attempt = model.quizAttempt(course, id)
    val answers = attempt.answers
    val results = attempt.results
    val submitting = attempt.submitting
    val reviewed = results != null
    fun update(key: String, value: Any) = model.editQuizAnswer(course, id, key, value)
    if (questions.isEmpty()) {
        Text(uiText(R.string.ui_no_questions_in_this_scene))
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        questions.forEachIndexed { index, question ->
            val questionId = quizQuestionId(question, index)
            val points = question.optInt("points", 1).coerceAtLeast(1)
            val result = results.objects().firstOrNull { it.str("questionId") == questionId }
            val type = question.str("type")
            Surface(Modifier.fillMaxWidth(), shape = CardShape, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("${index + 1}. ${plainText(question.str("question"))}",
                        fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
                    Text(uiText(when (type) {
                        "multiple" -> R.string.ui_1_d_pts_multiple_choice
                        "short_answer" -> R.string.ui_1_d_pts_short_answer
                        else -> R.string.ui_1_d_pts_single_choice
                    }, points),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (type == "short_answer") {
                        OutlinedTextField(answers.str(questionId), { update(questionId, it.take(5_000)) },
                            modifier = Modifier.fillMaxWidth(), enabled = !reviewed && !submitting,
                            label = { Text(uiText(R.string.ui_answer)) }, minLines = 2)
                    } else {
                        val selected = answers.optJSONArray(questionId).strings()
                        question.items("options").forEach { option ->
                            val value = option.str("value")
                            val picked = value in selected
                            val toggle: () -> Unit = {
                                val next = if (type != "multiple") listOf(value)
                                else if (picked) selected - value else selected + value
                                update(questionId, JSONArray(next))
                            }
                            Row(Modifier.fillMaxWidth().clickable(enabled = !reviewed && !submitting, onClick = toggle)
                                .padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (type == "multiple") Checkbox(picked, null, Modifier.padding(horizontal = 7.dp))
                                else RadioButton(picked, null, Modifier.padding(horizontal = 7.dp))
                                Text(plainText(option.str("label", value)), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                    if (result != null) {
                        val score = if (result.isNull("earned")) "待自评" else "${result.optInt("earned")} / $points 分"
                        Text(score, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                        val expected = quizAnswerKey(question)
                        val expectedText = expected.map { value ->
                            question.items("options").firstOrNull { it.str("value") == value }?.str("label", value) ?: value
                        }.joinToString("、")
                        if (expectedText.isNotBlank()) Text(uiText(R.string.ui_answer_key_1_s, plainText(expectedText)), style = MaterialTheme.typography.bodySmall)
                        listOf(result.str("aiComment"), question.str("analysis")).filter(String::isNotBlank).forEach {
                            Text(plainText(it), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        if (reviewed) {
            val marked = results.objects().filterNot { it.isNull("earned") }
            Text(uiText(R.string.ui_score_1_d_2_d, marked.sumOf { it.optInt("earned") }, questions.sumOf { it.optInt("points", 1).coerceAtLeast(1) }),
                fontWeight = FontWeight.Bold)
            if (marked.size < questions.size) Text(uiText(R.string.ui_some_questions_need_self_assessment), style = MaterialTheme.typography.bodySmall)
            OutlinedButton({ model.resetQuiz(course, id) }) { Text(uiText(R.string.ui_try_again)) }
        } else {
            Button(
                enabled = attempt.allAnswered(questions) && !submitting,
                onClick = { model.submitQuiz(course, id, questions) },
            ) { Text(if (submitting) uiText(R.string.ui_grading) else uiText(R.string.ui_submit_quiz)) }
        }
    }
}

@Composable
private fun WhiteboardDialog(model: ClassroomViewModel, course: Course) {
    val content = model.board
    AlertDialog(onDismissRequest = { model.changeBoard(false) }, title = { Text(uiText(R.string.ui_whiteboard)) },
        text = {
            if (content.isEmpty()) Text(uiText(R.string.ui_explanations_charts_and_examples_will_appear))
            else WhiteboardContent(content, course, model.repo)
        },
        confirmButton = { TextButton({ model.changeBoard(false) }) { Text(uiText(R.string.ui_close)) } })
}
