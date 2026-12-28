package org.openmaic.mobile

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

internal data class StudyCopy(
    val session: String? = null,
    val seq: Long? = null,
    val scene: String = "",
    val notes: String = "",
)

@Composable
internal fun StudySync(model: ClassroomViewModel) {
    val course = model.course ?: return
    if (course.guide || !course.finished || course.server.isBlank() || course.scenes.isEmpty()) return
    OutlinedButton(onClick = model::previewStudy, enabled = !model.busy) { Text(uiText(R.string.ui_sync_notes_and_progress)) }
    val copy = model.studyCopy ?: return
    val page = course.scenes.indexOfFirst { it.str("id") == copy.scene }
    AlertDialog(
        onDismissRequest = model::dismissStudy,
        title = { Text(uiText(R.string.ui_sync_notes_and_progress)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(course.server)
                Text(uiText(R.string.ui_only_the_same_service_identity_can_read_this))
                Text(uiCount(R.plurals.ui_local_page_1_d_2_d_characters, model.notes.length, model.page + 1, model.notes.length))
                if (copy.seq == null) Text(uiText(R.string.ui_no_remote_copy)) else {
                    Text(if (page < 0) uiText(R.string.ui_original_scene_removed) else uiCount(R.plurals.ui_remote_page_1_d_2_d_characters, copy.notes.length, page + 1, copy.notes.length))
                    Text(copy.notes.take(240) + if (copy.notes.length > 240) "…" else "")
                    Text(uiText(R.string.ui_restoring_replaces_your_local_notes_and_posit))
                }
            }
        },
        confirmButton = { Button({ model.transferStudy(true) }) { Text(uiText(R.string.ui_upload_alt)) } },
        dismissButton = {
            if (copy.seq != null && page >= 0) TextButton({ model.transferStudy(false) }) { Text(uiText(R.string.ui_restore_locally)) }
            TextButton(model::dismissStudy) { Text(uiText(R.string.ui_cancel)) }
        },
    )
}
