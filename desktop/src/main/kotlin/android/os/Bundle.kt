package android.os

interface Parcelable {
    interface Creator<T>
}

/** A map with Android's names for putting and getting. */
class Bundle(initial: Bundle? = null) {
    private val values = LinkedHashMap<String, Any?>()

    constructor() : this(null as Bundle?)
    constructor(capacity: Int) : this(null as Bundle?)

    init {
        initial?.let { values.putAll(it.values) }
    }

    fun containsKey(key: String) = values.containsKey(key)
    fun keySet(): Set<String> = values.keys
    val isEmpty: Boolean get() = values.isEmpty()
    fun size() = values.size
    fun remove(key: String) {
        values.remove(key)
    }

    fun putAll(other: Bundle) = values.putAll(other.values)
    fun putString(key: String, value: String?) {
        values[key] = value
    }

    fun putBoolean(key: String, value: Boolean) {
        values[key] = value
    }

    fun putInt(key: String, value: Int) {
        values[key] = value
    }

    fun putLong(key: String, value: Long) {
        values[key] = value
    }

    fun putFloat(key: String, value: Float) {
        values[key] = value
    }

    fun putStringArray(key: String, value: Array<String>?) {
        values[key] = value
    }

    fun putStringArrayList(key: String, value: ArrayList<String>?) {
        values[key] = value
    }

    fun putBundle(key: String, value: Bundle?) {
        values[key] = value
    }

    fun getString(key: String): String? = values[key] as? String
    fun getString(key: String, fallback: String): String = getString(key) ?: fallback
    fun getBoolean(key: String, fallback: Boolean = false) = values[key] as? Boolean ?: fallback
    fun getInt(key: String, fallback: Int = 0) = values[key] as? Int ?: fallback
    fun getLong(key: String, fallback: Long = 0L) = values[key] as? Long ?: fallback
    fun getFloat(key: String, fallback: Float = 0f) = values[key] as? Float ?: fallback

    @Suppress("UNCHECKED_CAST")
    fun getStringArray(key: String): Array<String>? = values[key] as? Array<String>

    @Suppress("UNCHECKED_CAST")
    fun getStringArrayList(key: String): ArrayList<String>? = values[key] as? ArrayList<String>
    fun getBundle(key: String): Bundle? = values[key] as? Bundle

    companion object {
        @JvmField val EMPTY = Bundle()
    }
}
