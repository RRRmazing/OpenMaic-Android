package org.openmaic.mobile

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun MaterialsDialog(model: ClassroomViewModel, state: Materials) {
    val file = state.selected
    val op = state.action
    val available = !model.busy
    fun back() {
        if (!available) return
        state.error = ""
        state.message = ""
        when {
            op != null -> state.action = null
            file != null -> state.selected = null
            else -> model.closeMaterials()
        }
    }
    Dialog(::back, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(op?.type?.label ?: if (file != null) uiText(R.string.ui_file_details) else uiText(R.string.ui_library),
                        Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(::back, enabled = available) { Text(if (file == null && op == null) uiText(R.string.ui_close) else uiText(R.string.ui_back)) }
                }
                if (!available) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (state.message.isNotBlank()) Text(state.message, color = MaterialTheme.colorScheme.primary)
                if (state.error.isNotBlank()) Text(state.error, color = MaterialTheme.colorScheme.error)
                when {
                    op != null -> MaterialForm(model, state, op)
                    file != null -> MaterialDetails(model, state, file)
                    else -> MaterialList(model, state)
                }
            }
        }
    }
}

@Composable
private fun MaterialList(model: ClassroomViewModel, state: Materials) {
    val upload = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.updateMaterials(upload = uri)
    }
    val available = !model.busy
    val page = state.page
    val current = page.folders.find { it.id == state.folder }
    var menu by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(state.query, { state.query = it }, Modifier.weight(1f), enabled = available,
            singleLine = true, label = { Text(uiText(R.string.ui_file_name_or_type)) })
        TextButton({ model.listMaterials() }, enabled = available) {
            Text(if (state.query.trim() == state.filter) "刷新" else "搜索")
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        Box {
            TextButton({ menu = true }, enabled = available) {
                Text((current?.name ?: if (state.folder.isEmpty()) "全部资料" else "未归档") + " ▾")
            }
            DropdownMenu(menu, { menu = false }) {
                fun choose(id: String) { menu = false; model.listMaterials(id) }
                DropdownMenuItem({ Text(uiText(R.string.ui_all_materials)) }, { choose("") })
                DropdownMenuItem({ Text(uiText(R.string.ui_unfiled_alt)) }, { choose("unfiled") })
                page.folders.forEach { folder ->
                    DropdownMenuItem({ Text("${folder.name} (${folder.count})") }, { choose(folder.id) })
                }
            }
        }
        if (state.rewrite == null) {
            TextButton({ upload.launch(arrayOf("*/*")) }, enabled = available) { Text(uiText(R.string.ui_upload)) }
            TextButton({ state.action = MaterialAction(MaterialOp.CREATE) }, enabled = available) { Text(uiText(R.string.ui_new_folder)) }
        }
    }
    if (current != null && state.rewrite == null) {
        Row {
            listOf(MaterialOp.FOLDER_NAME, MaterialOp.FOLDER_DELETE).forEach { type ->
                TextButton({ state.action = MaterialAction(type, current.id, current.name) }, enabled = available) {
                    Text(type.label)
                }
            }
        }
    }
    Text(if (state.rewrite != null) "选择 UTF-8 文本，最多引用前 3000 字符" else page.usage,
        style = MaterialTheme.typography.bodySmall)
    Spacer(Modifier.height(10.dp))
    if (page.files.isEmpty() && available && state.error.isBlank()) Text(uiText(R.string.ui_no_matching_materials))
    key(state.folder, state.filter) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(page.files, key = { it.id }) { file ->
                Card({ model.inspectMaterial(file) }, Modifier.fillMaxWidth(), enabled = available) {
                    Column(Modifier.padding(16.dp)) {
                        Text(file.name, style = MaterialTheme.typography.titleMedium)
                        Text(file.summary, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (page.next.isNotEmpty()) item {
                TextButton({ model.listMaterials(more = true) }, enabled = available) { Text(uiText(R.string.ui_load_more)) }
            }
        }
    }
}

@Composable
private fun MaterialDetails(model: ClassroomViewModel, state: Materials, file: MaterialFile) {
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        if (it != null) model.saveOriginal(file, it)
    }
    val available = !model.busy
    val detail = state.detail ?: file.extraction
    val status = detail.str("status")
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(file.name, style = MaterialTheme.typography.headlineSmall)
        Text("原件 · ${file.original}\n${file.mime} · ${extractionLabel(detail)}")
        for ((key, label) in listOf("textChars" to "字符", "pageCount" to "页数", "imageCount" to "图片")) {
            if (!detail.isNull(key)) Text("$label · ${detail.optInt(key)}")
        }
        if (status == "failed") Text(detail.str("reasonCode", detail.str("errorCode", "请检查原件并重试")))
        Row {
            TextButton({ model.inspectMaterial(file) }, enabled = available) { Text(uiText(R.string.ui_refresh_details)) }
            TextButton({ save.launch(file.original) }, enabled = available) { Text(uiText(R.string.ui_save_original)) }
        }
        if (state.rewrite != null) {
            if (file.text) Button({ model.useMaterial(file) }, enabled = available) { Text(uiText(R.string.ui_cite_excerpt)) }
            else Text(uiText(R.string.ui_page_edits_accept_utf_8_plain_text_markdown_a))
        } else {
            if (status == "ready") Button({ model.useMaterial(file) }, enabled = available) { Text(uiText(R.string.ui_use_to_create_a_course)) }
            else Text(if (status == "done") "此提取格式仅供智能体使用。可保存原件后从首页添加。"
                else "经典提取完成后可添加到课程生成。")
            val actions = listOfNotNull(
                MaterialOp.EXTRACT.takeIf { status in listOf("failed", "idle", "") },
                MaterialOp.MOVE, MaterialOp.RENAME, MaterialOp.DELETE)
            actions.forEach { type ->
                OutlinedButton({ state.action = MaterialAction(type, file.id, file.name) },
                    Modifier.fillMaxWidth(), enabled = available) { Text(type.label) }
            }
        }
    }
}

@Composable
private fun MaterialForm(model: ClassroomViewModel, state: Materials, op: MaterialAction) {
    var name by remember(op) { mutableStateOf(op.name) }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val available = !model.busy
        if (op.type == MaterialOp.MOVE) {
            Text(op.name)
            TextButton({ model.updateMaterials(op) }, enabled = available) { Text(uiText(R.string.ui_unfiled_alt)) }
            state.page.folders.forEach { folder ->
                TextButton({ model.updateMaterials(op, folder.id) }, enabled = available) { Text(folder.name) }
            }
        } else {
            when (op.type) {
                MaterialOp.DELETE -> Text("永久删除「${op.name}」及其派生资料？此操作无法撤销。")
                MaterialOp.FOLDER_DELETE -> Text("删除「${op.name}」？资料将移至未归档。")
                MaterialOp.EXTRACT -> Text("对「${op.name}」请求提取？完成后请刷新查看。")
                else -> OutlinedTextField(name, { name = it }, singleLine = true, enabled = available,
                    label = { Text(uiText(R.string.ui_name)) })
            }
            Button({ model.updateMaterials(op, name) }, enabled = available && name.isNotBlank()) { Text(uiText(R.string.ui_confirm)) }
        }
    }
}
