package androidx.activity.result

class ActivityResult(val resultCode: Int, val data: android.content.Intent?)

class PickVisualMediaRequest(val type: Any? = null)

class ActivityResultLauncher<I>(private val ask: (I) -> Unit) {
    fun launch(input: I) = javax.swing.SwingUtilities.invokeLater { ask(input) }
}
