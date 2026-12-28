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

    fun putCharSequence(key: String, value: CharSequence?) {
        values[key] = value
    }

    fun getCharSequence(key: String): CharSequence? = values[key] as? CharSequence?

    fun putBinder(key: String, value: IBinder?) {
        values[key] = value
    }

    fun getBinder(key: String): IBinder? = values[key] as? IBinder?

    fun putBooleanArray(key: String, value: BooleanArray?) {
        values[key] = value
    }

    fun getBooleanArray(key: String): BooleanArray? = values[key] as? BooleanArray?

    fun putByteArray(key: String, value: ByteArray?) {
        values[key] = value
    }

    fun getByteArray(key: String): ByteArray? = values[key] as? ByteArray?

    fun putIntArray(key: String, value: IntArray?) {
        values[key] = value
    }

    fun getIntArray(key: String): IntArray? = values[key] as? IntArray?

    fun putLongArray(key: String, value: LongArray?) {
        values[key] = value
    }

    fun getLongArray(key: String): LongArray? = values[key] as? LongArray?

    fun putIntegerArrayList(key: String, value: ArrayList<Int>?) {
        values[key] = value
    }

    @Suppress("UNCHECKED_CAST")
    fun getIntegerArrayList(key: String): ArrayList<Int>? = values[key] as? ArrayList<Int>?

    fun putParcelableArrayList(key: String, value: ArrayList<out Parcelable>?) {
        values[key] = value
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Parcelable> getParcelableArrayList(key: String): ArrayList<T>? = values[key] as? ArrayList<T>

    fun putSerializable(key: String, value: java.io.Serializable?) {
        values[key] = value
    }

    fun getSerializable(key: String): java.io.Serializable? = values[key] as? java.io.Serializable?

    fun putParcelable(key: String, value: Parcelable?) {
        values[key] = value
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Parcelable> getParcelable(key: String): T? = values[key] as? T

    fun getBoolean(key: String): Boolean = values[key] as? Boolean ?: false

    fun getInt(key: String): Int = values[key] as? Int ?: 0

    fun getLong(key: String): Long = values[key] as? Long ?: 0L

    fun getFloat(key: String): Float = values[key] as? Float ?: 0f

    fun setClassLoader(loader: ClassLoader?) = Unit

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
