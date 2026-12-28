package androidx.lifecycle

/** Android's view model that holds the application, over the multiplatform ViewModel. */
open class AndroidViewModel(private val application: android.app.Application) : ViewModel() {
    @Suppress("UNCHECKED_CAST")
    fun <T : android.app.Application> getApplication(): T = application as T
}
