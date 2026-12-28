package androidx.activity.result.contract

import android.net.Uri
import androidx.activity.result.ActivityResult
import androidx.activity.result.PickVisualMediaRequest
import java.io.File
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter

/** What came back from a dialog; no answer at all is null. */
class Answer<O>(val value: O)

abstract class ActivityResultContract<I, O> {
    abstract fun ask(input: I): Answer<O>?
}

private fun choose(save: String? = null, setup: JFileChooser.() -> Unit = {}): List<Uri> {
    val chooser = JFileChooser().apply(setup)
    save?.let { chooser.selectedFile = File(it) }
    val answer = if (save != null) chooser.showSaveDialog(null) else chooser.showOpenDialog(null)
    if (answer != JFileChooser.APPROVE_OPTION) return emptyList()
    val files = chooser.selectedFiles.takeIf { it.isNotEmpty() } ?: arrayOf(chooser.selectedFile)
    return files.map(Uri::fromFile)
}

object ActivityResultContracts {
    class CreateDocument(mimeType: String) : ActivityResultContract<String, Uri?>() {
        override fun ask(input: String) = Answer(choose(save = input).firstOrNull())
    }

    class OpenDocumentTree : ActivityResultContract<Uri?, Uri?>() {
        override fun ask(input: Uri?) =
            Answer(choose { fileSelectionMode = JFileChooser.DIRECTORIES_ONLY }.firstOrNull())
    }

    class OpenMultipleDocuments : ActivityResultContract<Array<String>, List<Uri>>() {
        override fun ask(input: Array<String>) = Answer(choose { isMultiSelectionEnabled = true })
    }

    class RequestPermission : ActivityResultContract<String, Boolean>() {
        override fun ask(input: String) = Answer(true)
    }

    /** These start Android screens, of which there are none. */
    class StartActivityForResult : ActivityResultContract<android.content.Intent, ActivityResult>() {
        override fun ask(input: android.content.Intent): Answer<ActivityResult>? = null
    }

    class PickVisualMedia : ActivityResultContract<PickVisualMediaRequest, Uri?>() {
        object ImageOnly

        override fun ask(input: PickVisualMediaRequest) = Answer(
            choose { fileFilter = FileNameExtensionFilter("Pictures", "jpg", "jpeg", "png", "webp") }.firstOrNull(),
        )
    }
}
