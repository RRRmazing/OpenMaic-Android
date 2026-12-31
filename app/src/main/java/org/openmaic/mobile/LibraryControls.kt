package org.openmaic.mobile

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal sealed interface FolderDialog {
    data class Edit(val folder: CourseFolder? = null) : FolderDialog
    data class Delete(val folder: CourseFolder) : FolderDialog
    data class Move(val card: CourseCard) : FolderDialog
}

@Composable
internal fun LibraryControls(model: ClassroomViewModel) {
    val folders = model.folders
    if (model.cards.isNotEmpty() || model.search.isNotEmpty()) {
        OutlinedTextField(model.search, { model.search = it }, Modifier.fillMaxWidth().padding(top = 8.dp),
            singleLine = true, label = { Text(uiText(R.string.ui_search_titles_and_descriptions)) },
            trailingIcon = {
                if (model.search.isNotEmpty()) TextButton({ model.search = "" }) { Text(uiText(R.string.ui_clear)) }
            })
    }
    if (folders == null) return
    val current = folders.firstOrNull { it.id == model.folderFilter }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(model.folderFilter == null, { model.folderFilter = null }, { Text(uiText(R.string.ui_all)) })
            FilterChip(model.folderFilter == "", { model.folderFilter = "" }, { Text(uiText(R.string.ui_unfiled)) })
        }
        Box {
            var expanded by remember { mutableStateOf(false) }
            TextButton({ expanded = true }, enabled = !model.busy) { Text(uiText(R.string.ui_folders)) }
            DropdownMenu(expanded, { expanded = false }) {
                DropdownMenuItem({ Text(uiText(R.string.ui_new_folder)) }, {
                    expanded = false
                    model.showFolderDialog(FolderDialog.Edit())
                })
                if (current != null) {
                    DropdownMenuItem({ Text(uiText(R.string.ui_rename_folder)) }, {
                        expanded = false
                        model.showFolderDialog(FolderDialog.Edit(current))
                    })
                    DropdownMenuItem({ Text(uiText(R.string.ui_delete_folder)) }, {
                        expanded = false
                        model.showFolderDialog(FolderDialog.Delete(current))
                    })
                }
            }
        }
    }
    if (folders.isNotEmpty()) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            folders.forEach { folder ->
                FilterChip(current == folder, { model.folderFilter = folder.id }, { Text(folder.name) })
            }
        }
    }
}

// Match the width calculation in OpenMAIC's folder-name-validation.ts.
private val wide = Regex("[\u1100-\u115F\u2E80-\uA4CF\uAC00-\uD7A3\uF900-\uFAFF\uFE10-\uFE19\uFE30-\uFE6F\uFF00-\uFF60\uFFE0-\uFFE6]")

@Composable
internal fun FolderPrompt(model: ClassroomViewModel, action: FolderDialog) {
    val folders = model.folders ?: return
    val original = (action as? FolderDialog.Edit)?.folder
    var name by rememberSaveable(action) { mutableStateOf(original?.name.orEmpty()) }
    val trimmed = name.trim()
    val validation = when {
        action !is FolderDialog.Edit -> ""
        trimmed.codePointCount(0, trimmed.length) + wide.findAll(trimmed).count() > 40 ->
            "名称过长，最多 20 个汉字或 40 个半角字符"
        original == null && folders.size >= 50 -> "文件夹已达到 50 个上限"
        folders.any { it.id != original?.id && it.name == trimmed } -> "文件夹名称已存在"
        else -> ""
    }
    val dismiss = { if (!model.busy) model.showFolderDialog(null) }
    AlertDialog(onDismissRequest = dismiss,
        title = {
            Text(when (action) {
                is FolderDialog.Edit -> if (original == null) "新建文件夹" else "重命名文件夹"
                is FolderDialog.Delete -> "删除文件夹"
                is FolderDialog.Move -> "移动到文件夹"
            })
        },
        text = {
            Column {
                when (action) {
                    is FolderDialog.Edit -> OutlinedTextField(name, { name = it },
                        label = { Text(uiText(R.string.ui_folder_name)) }, singleLine = true, enabled = !model.busy,
                        isError = validation.isNotEmpty())
                    is FolderDialog.Delete -> Text("删除「${action.folder.name}」？其中的课程将移到「未分类」，课程内容会保留。")
                    is FolderDialog.Move -> {
                        Text(action.card.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                            for (folder in listOf(null) + folders) {
                                val current = folder?.id == action.card.folderId
                                TextButton({ model.confirmFolder(destination = folder?.id) },
                                    Modifier.fillMaxWidth(), enabled = !current && !model.busy) {
                                    Text((folder?.name ?: "未分类") + if (current) "（当前）" else "")
                                }
                            }
                        }
                    }
                }
                val error = validation.ifEmpty { model.folderError }
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            when (action) {
                is FolderDialog.Edit -> TextButton({ model.confirmFolder(trimmed) },
                    enabled = !model.busy && trimmed.isNotEmpty() && trimmed != original?.name && validation.isEmpty()) {
                    Text(uiText(R.string.ui_save))
                }
                is FolderDialog.Delete -> TextButton({ model.confirmFolder() }, enabled = !model.busy) { Text(uiText(R.string.ui_delete)) }
                is FolderDialog.Move -> Unit
            }
        },
        dismissButton = { TextButton(dismiss, enabled = !model.busy) { Text(uiText(R.string.ui_cancel)) } })
}
