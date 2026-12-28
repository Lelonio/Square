package androidx.activity.result

class ActivityResult(val resultCode: Int, val data: android.content.Intent?)

class PickVisualMediaRequest(val type: Any? = null)

class ActivityResultLauncher<I> {
    fun launch(input: I) {
        System.err.println("Choosing files is not supported on Windows yet")
    }
}
