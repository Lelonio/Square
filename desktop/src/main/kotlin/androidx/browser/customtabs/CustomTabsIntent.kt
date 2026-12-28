package androidx.browser.customtabs

/** The sign-in page opens in the computer's own browser. */
class CustomTabsIntent private constructor() {
    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW)

    fun launchUrl(context: android.content.Context, url: android.net.Uri) {
        intent.data = url
        context.startActivity(intent)
    }

    class Builder {
        fun build() = CustomTabsIntent()
    }
}
