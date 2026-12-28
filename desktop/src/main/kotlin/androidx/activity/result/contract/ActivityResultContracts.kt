package androidx.activity.result.contract

import androidx.activity.result.ActivityResult
import androidx.activity.result.PickVisualMediaRequest
import android.net.Uri

open class ActivityResultContract<I, O>

object ActivityResultContracts {
    class CreateDocument(mimeType: String) : ActivityResultContract<String, Uri?>()
    class OpenDocumentTree : ActivityResultContract<Uri?, Uri?>()
    class OpenMultipleDocuments : ActivityResultContract<Array<String>, List<Uri>>()
    class RequestPermission : ActivityResultContract<String, Boolean>()
    class StartActivityForResult : ActivityResultContract<android.content.Intent, ActivityResult>()
    class PickVisualMedia : ActivityResultContract<PickVisualMediaRequest, Uri?>() {
        object ImageOnly
    }
}
