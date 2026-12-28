package android.content

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

interface SharedPreferences {
    val all: Map<String, *>
    fun contains(key: String): Boolean
    fun getString(key: String, fallback: String?): String?
    fun getStringSet(key: String, fallback: Set<String>?): Set<String>?
    fun getInt(key: String, fallback: Int): Int
    fun getLong(key: String, fallback: Long): Long
    fun getFloat(key: String, fallback: Float): Float
    fun getBoolean(key: String, fallback: Boolean): Boolean
    fun edit(): Editor
    fun registerOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener)
    fun unregisterOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener)

    fun interface OnSharedPreferenceChangeListener {
        fun onSharedPreferenceChanged(preferences: SharedPreferences, key: String?)
    }

    interface Editor {
        fun putString(key: String, value: String?): Editor
        fun putStringSet(key: String, value: Set<String>?): Editor
        fun putInt(key: String, value: Int): Editor
        fun putLong(key: String, value: Long): Editor
        fun putFloat(key: String, value: Float): Editor
        fun putBoolean(key: String, value: Boolean): Editor
        fun remove(key: String): Editor
        fun clear(): Editor
        fun apply()
        fun commit(): Boolean
    }
}

/** Preferences kept as one JSON file for each name. */
internal class FilePreferences private constructor(private val file: File, private val codec: Codec) : SharedPreferences {
    /** How the file's text is kept on disk. */
    class Codec(val read: (ByteArray) -> String, val write: (String) -> ByteArray)

    private val values = JSONObject(if (file.length() > 0) codec.read(file.readBytes()) else "{}")
    private val listeners = CopyOnWriteArrayList<SharedPreferences.OnSharedPreferenceChangeListener>()

    override val all: Map<String, *>
        @Synchronized get() = values.keySet().associateWith { values.get(it) }

    @Synchronized override fun contains(key: String) = values.has(key)
    @Synchronized override fun getString(key: String, fallback: String?) = values.opt(key) as? String ?: fallback
    @Synchronized override fun getStringSet(key: String, fallback: Set<String>?): Set<String>? =
        values.optJSONArray(key)?.let { array -> (0 until array.length()).mapTo(mutableSetOf(), array::getString) } ?: fallback
    @Synchronized override fun getInt(key: String, fallback: Int) = values.optInt(key, fallback)
    @Synchronized override fun getLong(key: String, fallback: Long) = values.optLong(key, fallback)
    @Synchronized override fun getFloat(key: String, fallback: Float) =
        values.optDouble(key, fallback.toDouble()).toFloat()
    @Synchronized override fun getBoolean(key: String, fallback: Boolean) = values.optBoolean(key, fallback)

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        listeners += listener
    }

    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        listeners -= listener
    }

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val changes = LinkedHashMap<String, Any?>()
        private var cleared = false

        private fun set(key: String, value: Any?) = apply { changes[key] = value }
        override fun putString(key: String, value: String?) = set(key, value)
        override fun putStringSet(key: String, value: Set<String>?) = set(key, value?.let { JSONArray(it) })
        override fun putInt(key: String, value: Int) = set(key, value)
        override fun putLong(key: String, value: Long) = set(key, value)
        override fun putFloat(key: String, value: Float) = set(key, value.toDouble())
        override fun putBoolean(key: String, value: Boolean) = set(key, value)
        override fun remove(key: String) = set(key, null)
        override fun clear() = apply { cleared = true }
        override fun apply() {
            commit()
        }

        override fun commit(): Boolean {
            synchronized(this@FilePreferences) {
                if (cleared) values.keySet().toList().forEach(values::remove)
                changes.forEach { (key, value) -> if (value == null) values.remove(key) else values.put(key, value) }
                file.writeBytes(codec.write(values.toString()))
            }
            changes.keys.forEach { key -> listeners.forEach { it.onSharedPreferenceChanged(this@FilePreferences, key) } }
            return true
        }
    }

    companion object {
        private val open = ConcurrentHashMap<String, FilePreferences>()
        private val plain = Codec({ it.toString(Charsets.UTF_8) }, { it.toByteArray() })
        @JvmStatic
        fun of(file: File, codec: Codec = plain) = open.getOrPut(file.absolutePath) { FilePreferences(file, codec) }
    }
}
