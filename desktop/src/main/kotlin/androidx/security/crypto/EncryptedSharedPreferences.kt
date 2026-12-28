package androidx.security.crypto

import android.content.Context
import android.content.FilePreferences
import android.content.SharedPreferences
import com.sun.jna.platform.win32.Crypt32Util
import java.io.File

/** Sign-in tokens, encrypted by Windows for this user account (DPAPI). */
object EncryptedSharedPreferences {
    enum class PrefKeyEncryptionScheme { AES256_SIV }
    enum class PrefValueEncryptionScheme { AES256_GCM }

    fun create(
        context: Context,
        fileName: String,
        key: MasterKey,
        keys: PrefKeyEncryptionScheme,
        values: PrefValueEncryptionScheme,
    ): SharedPreferences = FilePreferences.of(
        File(context.filesDir, "$fileName.secret"),
        FilePreferences.Codec(
            { Crypt32Util.cryptUnprotectData(it).toString(Charsets.UTF_8) },
            { Crypt32Util.cryptProtectData(it.toByteArray()) },
        ),
    )
}

class MasterKey private constructor() {
    enum class KeyScheme { AES256_GCM }

    class Builder(context: Context) {
        fun setKeyScheme(scheme: KeyScheme) = this
        fun build() = MasterKey()
    }
}
