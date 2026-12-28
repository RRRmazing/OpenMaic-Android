package org.openmaic.mobile

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
internal fun ImportButton(model: ClassroomViewModel) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) model.importCourse(it)
    }
    TextButton({ picker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
        enabled = !model.busy) { Text(uiText(R.string.ui_import_zip)) }
}

@Composable
internal fun LocalCourses(model: ClassroomViewModel) {
    var removing by remember { mutableStateOf<LocalCourse?>(null) }
    for (local in model.localCourses) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ model.openLocal(local) }, Modifier.weight(1f), enabled = !model.busy) {
                Text(uiText(R.string.ui_local) + local.label)
            }
            TextButton({ removing = local }, enabled = !model.busy) { Text(uiText(R.string.ui_remove)) }
        }
    }
    removing?.let { local ->
        AlertDialog({ removing = null }, title = { Text(uiText(R.string.ui_remove_local_copy)) },
            text = { Text(uiText(R.string.ui_remove_1_s_and_its_progress_notes_drafts_and, local.label)) },
            confirmButton = { TextButton({ model.removeLocal(local); removing = null }) { Text(uiText(R.string.ui_confirm_removal)) } },
            dismissButton = { TextButton({ removing = null }) { Text(uiText(R.string.ui_cancel)) } })
    }
}

@Composable
internal fun ExportDialog(model: ClassroomViewModel, course: Course) {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) result.data?.data?.let { model.exportCourse(course, it) }
    }
    val kind = model.exportKind
    val saved = model.savedExport
    fun dismiss() { if (!model.busy) model.showExport = false }
    AlertDialog(::dismiss, title = { Text(uiText(R.string.ui_export_course)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(course.title + uiCount(R.plurals.ui_1_d_scenes_alt, course.scenes.size, course.scenes.size))
            if (!course.finished) Text(uiText(R.string.ui_generation_is_in_progress_only_loaded_scenes))
            ExportKind.entries.forEach { format ->
                FilterChip(kind == format, {
                    model.exportKind = format
                    model.exportError = ""
                    model.savedExport = null
                }, { Text(uiText(format.label) + "  ·  ." + format.suffix) }, enabled = !model.busy)
            }
            Text(uiText(kind.detail))
            if (kind == ExportKind.ARCHIVE && course.archive == null) {
                OutlinedButton({ model.exportCourse(course, null) }, enabled = !model.busy) { Text(uiText(R.string.ui_save_offline_copy)) }
                Text(uiText(R.string.ui_includes_progress_notes_images_slide_media_an),
                    style = MaterialTheme.typography.bodySmall)
            }
            if (kind != ExportKind.ARCHIVE && kind != ExportKind.SCRIPT)
                Text(uiText(R.string.ui_interactive_scenes_and_projects_use_static_su), style = MaterialTheme.typography.bodySmall)
            if (model.busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(uiText(R.string.ui_creating_file))
            }
            if (model.exportError.isNotBlank()) Text(model.exportError, color = MaterialTheme.colorScheme.error)
            if (saved != null) {
                Text(uiText(R.string.ui_saved) + uiText(saved.first.label))
                OutlinedButton({
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = saved.first.mime
                        putExtra(Intent.EXTRA_STREAM, saved.second)
                        clipData = ClipData.newRawUri("OpenMAIC", saved.second)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching { context.startActivity(Intent.createChooser(send, "分享课程文件")) }
                        .onFailure { model.exportError = "无法打开系统分享面板" }
                }) { Text(uiText(R.string.ui_share)) }
            }
        }
    }, confirmButton = {
        if (model.busy) TextButton(model::cancelExport) { Text(uiText(R.string.ui_cancel_export)) }
        else Button({
            model.savedExport = null
            model.exportError = ""
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = kind.mime
                putExtra(Intent.EXTRA_TITLE, safeTitle(course.title) + "." + kind.suffix)
            }
            runCatching { picker.launch(intent) }.onFailure { model.exportError = "无法打开系统文件选择器" }
        }) { Text(uiText(R.string.ui_choose_destination)) }
    }, dismissButton = { TextButton(::dismiss, enabled = !model.busy) { Text(uiText(R.string.ui_close)) } })
}
