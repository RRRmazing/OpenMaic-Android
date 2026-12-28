package org.openmaic.mobile

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun ProjectDialog(model: ClassroomViewModel, session: ProjectSession) {
    val view = session.view
    val file = session.file
    var discard by remember { mutableStateOf(false) }
    fun back() {
        if (session.pending) return
        when {
            file?.dirty == true -> discard = true
            file != null -> session.file = null
            else -> model.closeProject()
        }
    }
    Dialog(::back, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(file?.path ?: view?.str("title", "项目工作区") ?: "项目工作区",
                        Modifier.weight(1f), maxLines = 2, style = MaterialTheme.typography.titleLarge)
                    if (session.pending) TextButton(session::stop) { Text(uiText(R.string.ui_stop_waiting)) }
                    else TextButton(::back) { Text(if (file == null) "退出项目" else "返回") }
                }
                if (session.pending) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (session.error.isNotBlank()) Text(session.error, color = MaterialTheme.colorScheme.error)
                if (session.info.isNotBlank()) Text(session.info, color = MaterialTheme.colorScheme.primary)
                if (view == null) {
                    if (!session.pending) Button(session::open) { Text(uiText(R.string.ui_reopen)) }
                } else if (file != null) {
                    FilePanel(session, file)
                } else if (session.seed != null) {
                    LegacyPanel(session, view)
                } else {
                    ModernPanel(session, view)
                }
            }
        }
        if (discard) AlertDialog({ discard = false }, title = { Text(uiText(R.string.ui_discard_file_changes)) },
            confirmButton = { TextButton({ session.file = null; discard = false }) { Text(uiText(R.string.ui_discard)) } },
            dismissButton = { TextButton({ discard = false }) { Text(uiText(R.string.ui_keep_editing)) } })
    }
}

@Composable
private fun ModernPanel(s: ProjectSession, v: JSONObject) {
    val evaluation = v.optJSONObject("evaluation")
    val running = v.optBoolean("busy")
    val done = v.optJSONObject("state")?.str("status") == "completed"
    val ready = v.optJSONObject("environment")?.optBoolean("ready") == true
    val actions = v.optJSONArray("actions").strings()
    val active = !s.pending && !running
    val working = evaluation?.str("state") in listOf("starting", "running")
    LaunchedEffect(v, s.pending, s.error) {
        if (!s.pending && s.error.isEmpty() && (running || working)) {
            delay(3000)
            s.refresh()
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        for (label in listOf("任务", "沙箱", "报告")) {
            FilterChip(s.tab == label, {
                s.tab = label
                if (label == "沙箱" && s.capabilities == null) s.features()
                if (label == "报告" && v.optBoolean("reportAvailable")) s.loadReport()
            }, { Text(label) }, enabled = !s.pending)
            Spacer(Modifier.width(6.dp))
        }
        TextButton(s::refresh, enabled = !s.pending) { Text(uiText(R.string.ui_refresh_progress)) }
    }
    key(s.tab) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when (s.tab) {
                "报告" -> ReportPanel(s, v)
                "沙箱" -> SandboxPanel(s, v, ready, active)
                else -> {
                    val position = v.optJSONObject("state")?.optJSONObject("position")
                    val milestones = v.items("milestones")
                    val current = milestones.find { it.str("id") == position?.str("milestoneId") }
                    Text(if (done) "项目已完成" else current?.str("title") ?: "项目里程碑",
                        style = MaterialTheme.typography.titleMedium)
                    if (current != null) Text(current.str("goal", current.str("outcome")))
                    if (milestones.isNotEmpty()) {
                        var expanded by remember { mutableStateOf(false) }
                        TextButton({ expanded = !expanded }) { Text("里程碑 · ${milestones.size} 项") }
                        if (expanded) milestones.forEachIndexed { i, m -> Text("${i + 1}. ${m.str("title")}  ${m.str("goal")}") }
                    }
                    v.optJSONObject("task")?.let { Text(it.str("title") + "\n" + it.str("goal")) }
                    if (!ready && !done) Button({ s.command("prepare") }, enabled = active) { Text(uiText(R.string.ui_prepare_sandbox)) }
                    if (running) {
                        Text(uiText(R.string.ui_mentor_is_working))
                        TextButton({ s.command("cancel") }, enabled = !s.pending) { Text(uiText(R.string.ui_stop_mentor)) }
                    }
                    if (v.optBoolean("needsOpening") && !done)
                        Button({ s.command("begin") }, enabled = ready && active) { Text(uiText(R.string.ui_start_mentor)) }
                    if (v.optJSONObject("roleRun")?.optBoolean("canRetry") == true)
                        TextButton({ s.command("retry") }, enabled = active && ready) { Text(uiText(R.string.ui_retry_mentor)) }
                    v.items("messages").takeLast(30).forEach { message ->
                        Text((if (message.str("role") == "user") "我 · " else "导师 · ") + message.str("text"))
                    }
                    val allowed = ready && active && !done && evaluation == null
                    if ("chat" in actions && !v.optBoolean("needsOpening")) {
                        Input(s, "向导师提问或提交思路")
                        Button({ s.command("chat", obj("text" to s.input.trim())) },
                            enabled = allowed && s.input.isNotBlank()) { Text(uiText(R.string.ui_send_to_mentor)) }
                    }
                    if ("decide" in actions) v.items("decisions").forEach { decision ->
                        key(decision.str("id")) { Decision(s, decision, allowed) }
                    }
                    if (v.items("questions").isNotEmpty()) key(v.getLong("revision")) {
                        Questions(s, v.items("questions"), allowed && "quiz" in actions)
                    }
                    if ("evaluate" in actions) Button({ s.command("evaluate") }, enabled = allowed) { Text(uiText(R.string.ui_evaluate)) }
                    if ("compile" in actions) Button({ s.command("compile") }, enabled = allowed) { Text(uiText(R.string.ui_build_project)) }
                    if (evaluation != null) {
                        Text(uiText(R.string.ui_result) + evaluation.str("state"))
                        SelectionContainer { Text(evaluation.str("stdout") + "\n" + evaluation.str("stderr")) }
                        Button({ s.command("collect", obj("evaluationId" to evaluation.getString("id"))) },
                            enabled = active && ready && !working) { Text(uiText(R.string.ui_collect_result)) }
                    }
                    if ("next" in actions) Button({ s.command("next") }, enabled = allowed) { Text(uiText(R.string.ui_next_alt)) }
                }
            }
        }
    }
}

@Composable
private fun Input(s: ProjectSession, label: String) {
    OutlinedTextField(s.input, { s.input = it.take(12000) }, Modifier.fillMaxWidth(),
        enabled = !s.pending, label = { Text(label) }, maxLines = 6)
}

@Composable
private fun Decision(s: ProjectSession, decision: JSONObject, enabled: Boolean) {
    var answer by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("") }
    Text(decision.str("prompt"))
    if (decision.str("responseType") == "text") OutlinedTextField(answer, { answer = it }, label = {
        Text(decision.str("responseLabel", "回答"))
    }) else decision.items("options").forEach { option ->
        FilterChip(answer == option.str("id"), { answer = option.str("id") }, { Text(option.str("label")) })
    }
    val required = decision.optBoolean("requiresRationale")
    if (required) OutlinedTextField(reason, { reason = it }, label = { Text(decision.str("rationaleLabel", "理由")) })
    Button({
        val fields = obj("decisionId" to decision.getString("id"), "chosen" to answer.trim())
        if (required) fields.put("rationale", reason.trim())
        s.command("decide", fields)
    }, enabled = enabled && answer.isNotBlank() && (!required || reason.isNotBlank())) { Text(uiText(R.string.ui_submit_decision)) }
}

@Composable
private fun Questions(s: ProjectSession, questions: List<JSONObject>, enabled: Boolean) {
    var answers by remember { mutableStateOf(List(questions.size) { -1 }) }
    questions.forEachIndexed { index, q ->
        Text(q.str("q"))
        q.optJSONArray("options").strings().forEachIndexed { n, title ->
            FilterChip(answers[index] == n, { answers = answers.toMutableList().apply { set(index, n) } },
                { Text(title) }, enabled = enabled)
        }
        q.optJSONObject("feedback")?.let { Text((if (it.optBoolean("passed")) "通过 " else "未通过 ") + it.str("explanation")) }
    }
    Button({ s.command("quiz", obj("answers" to JSONArray(answers))) },
        enabled = enabled && -1 !in answers) { Text(uiText(R.string.ui_submit_quiz)) }
}

@Composable
private fun SandboxPanel(s: ProjectSession, v: JSONObject, ready: Boolean, active: Boolean) {
    val caps = s.capabilities
    val completed = v.optBoolean("completedFilesAvailable")
    Text(if (completed) "已归档成果" else if (ready) "沙箱已就绪" else "沙箱未就绪",
        style = MaterialTheme.typography.titleMedium)
    if (v.optJSONObject("checkpointFailure") != null) Text(uiText(R.string.ui_archiving_failed_check_the_project_and_try_ag))
    if (v.optJSONObject("recovery")?.optBoolean("progressReset") == true) Text(uiText(R.string.ui_progress_was_reset_during_recovery))
    if (caps == null && !s.pending) TextButton(s::features) { Text(uiText(R.string.ui_check_sandbox_again)) }
    if (!ready && !completed) Button({ s.command("prepare") }, enabled = active) { Text(uiText(R.string.ui_prepare_sandbox)) }
    if (ready && caps?.optJSONObject("storage")?.optBoolean("available") == true) {
        Button({ s.command("checkpoint") }, enabled = active && v.isNull("evaluation")) { Text(uiText(R.string.ui_save_checkpoint)) }
    }
    if (completed || (ready && caps?.optJSONObject("files")?.optBoolean("text") == true)) {
        Text(uiText(R.string.ui_project_files))
        v.optJSONArray("files").strings().forEach { path ->
            OutlinedButton({ s.read(path) }, enabled = !s.pending) { Text(path) }
        }
    }
    v.optJSONObject("application")?.let { app ->
        Text(app.str("title") + "\n" + app.str("description"))
        if (ready && caps?.optJSONObject("preview")?.optBoolean("browser") == true) {
            val available = active && v.isNull("evaluation")
            Button({ s.application("open") }, enabled = available) { Text(uiText(R.string.ui_run_and_request_preview)) }
            if (app.optBoolean("standaloneFrontend"))
                OutlinedButton({ s.application("frontend") }, enabled = available) { Text(uiText(R.string.ui_standalone_preview)) }
            TextButton({ s.application("stop") }, enabled = available) { Text(uiText(R.string.ui_stop_app)) }
            s.preview?.let { url ->
                val context = LocalContext.current
                Text(uiText(R.string.ui_external_preview) + url.host)
                Button({
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url.toASCIIString()))) }
                        .onFailure { s.error = "无法打开浏览器" }
                }) { Text(uiText(R.string.ui_open_in_browser)) }
            }
        } else Text(uiText(R.string.ui_online_preview_is_unavailable))
    }
}

@Composable
private fun FilePanel(s: ProjectSession, file: ProjectFile) {
    var preview by remember(file) { mutableStateOf(false) }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(if (file.writable) "可编辑 · 保存时校验版本" else "当前阶段只读")
        if (file.path.endsWith(".html", true)) {
            TextButton({ preview = !preview }) { Text(if (preview) "查看源码" else "隔离预览") }
        }
        if (preview) {
            Text(uiText(R.string.ui_only_self_contained_content_runs_external_res))
            SceneContent(obj("type" to "interactive", "id" to file.path, "title" to file.path,
                "content" to obj("html" to file.text)), s.course, s.repo, null) { s.error = it }
        } else {
            OutlinedTextField(file.text, { if (it.length <= 64000) file.text = it },
                Modifier.fillMaxWidth(), minLines = 8, maxLines = 17, readOnly = !file.writable || s.pending,
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace))
            if (file.writable) Button({ s.command("save", obj("path" to file.path,
                "expectedHash" to file.data.getString("hash"), "text" to file.text)) },
                enabled = file.dirty && !s.pending) { Text(uiText(R.string.ui_save_file)) }
        }
    }
}

@Composable
private fun ReportPanel(s: ProjectSession, v: JSONObject) {
    if (!v.optBoolean("reportAvailable")) {
        Text(uiText(R.string.ui_complete_required_milestones_to_view_the_repo))
        return
    }
    TextButton({ s.loadReport() }, enabled = !s.pending) { Text(uiText(R.string.ui_refresh_report)) }
    val report = s.report ?: return
    report.optJSONObject("summary")?.let {
        Text("已完成 ${it.optInt("completedMilestones")} / ${it.optInt("totalMilestones")} 个里程碑")
        Text(it.optJSONArray("concepts").strings().joinToString(" · "))
    }
    report.items("milestones").forEach { m ->
        Text(m.str("title") + " · " + m.str("status"))
        report.items("outcomes").find { it.str("milestoneId") == m.str("id") }?.let { outcome ->
            outcome.optJSONObject("quiz")?.let { Text("测验 ${it.optInt("score")} / ${it.optInt("total")}") }
            if (outcome.str("tests").isNotEmpty()) Text(uiText(R.string.ui_test) + outcome.str("tests"))
        }
    }
    val analysis = report.optJSONObject("analysis")
    when (analysis?.str("status")) {
        "ready" -> analysis.items("findings").forEach { Text(it.str("title") + "\n" + it.str("detail")) }
        "generating" -> Text(uiText(R.string.ui_preparing_analysis_refresh_the_report_later))
        else -> Button({ s.loadReport(true) }, enabled = !s.pending &&
            (analysis?.str("status") != "failed" || analysis.optBoolean("canRetry"))) {
            Text(uiText(R.string.ui_analyze_progress))
        }
    }
    report.items("evidence").takeLast(20).forEach { Text(it.str("detail")) }
}

@Composable
private fun LegacyPanel(s: ProjectSession, v: JSONObject) {
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(uiText(R.string.ui_v2_progress_is_stored_in_this_visitor_s_local))
        val enabled = !s.pending
        val instructor = v.items("roles").find { it.str("type") == "instructor" }?.str("id")
        val thread = v.items("threads").find { it.str("agentId") == instructor }
        for (m in v.items("milestones")) {
            val id = m.str("id")
            Text(m.str("title") + " · " + m.str("status"), style = MaterialTheme.typography.titleMedium)
            if (m.str("status") == "locked") continue
            m.items("documents").forEach { Text(it.str("title") + "\n" + it.str("content")) }
            val tasks = m.items("microtasks")
            val current = tasks.find { it.str("status") == "in_progress" } ?: tasks.find { it.str("status") == "todo" }
            tasks.forEach { t ->
                val task = t.str("id")
                Text(t.str("title") + " · " + t.str("status"))
                if (t === current && m.str("status") == "active" && v.isNull("pendingHandover")) {
                    Text(t.str("learnerBrief", t.str("description")))
                    if (t.str("status") == "todo") Button({ s.legacy("start", id, task) }, enabled = enabled) { Text(uiText(R.string.ui_start_task)) }
                    else {
                        thread?.items("messages")?.takeLast(12)?.forEach { Text(it.str("content")) }
                        Input(s, "提交文本或向导师提问")
                        Button({ s.legacy("submit", id, task) }, enabled = enabled && s.input.isNotBlank()) { Text(uiText(R.string.ui_record_result)) }
                        if (thread != null) Button({ s.legacy("chat", id, task) },
                            enabled = enabled && s.input.isNotBlank()) { Text(uiText(R.string.ui_send_to_mentor)) }
                        if (v.optJSONObject("pendingTaskCompletion")?.str("microtaskId") == task) {
                            Button({ s.legacy("complete_pending_task", id, task) },
                                enabled = enabled) { Text(uiText(R.string.ui_mark_complete)) }
                        }
                    }
                }
                val submissions = v.items("submissions").filter { it.str("microtaskId") == task }
                if (submissions.isNotEmpty()) {
                    Text(uiText(R.string.ui_recent_result) + submissions.last().str("content"))
                    TextButton({ s.legacy("task", id, task) }, enabled = enabled) { Text(uiText(R.string.ui_evaluate_task)) }
                }
            }
            if (m.str("status") == "completed")
                TextButton({ s.legacy("milestone", id) }, enabled = enabled) { Text(uiText(R.string.ui_evaluate_milestone)) }
        }
        if (!v.isNull("pendingHandover"))
            Button({ s.legacy("continue_handover") }, enabled = enabled) { Text(uiText(R.string.ui_continue)) }
        if (v.str("status") == "completed")
            Button({ s.legacy("final") }, enabled = enabled) { Text(uiText(R.string.ui_project_assessment)) }
        v.items("evaluations").forEach { rating ->
            if (!rating.isNull("score")) Text("任务评分 · ${rating.optInt("score")} / 100")
            Text(rating.str("feedback"))
        }
    }
}
