package android.view

/** Phone screens have rounded corners; a window's are the desktop's business. */
class RoundedCorner(val radius: Int) {
    companion object {
        const val POSITION_TOP_LEFT = 0
    }
}

class WindowInsets {
    fun getRoundedCorner(position: Int): RoundedCorner? = null
}
