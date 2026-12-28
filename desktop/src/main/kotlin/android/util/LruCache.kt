package android.util

open class LruCache<K : Any, V : Any>(private val max: Int) {
    private val entries = LinkedHashMap<K, V>(16, 0.75f, true)

    @Synchronized operator fun get(key: K): V? = entries[key]

    @Synchronized fun put(key: K, value: V): V? {
        val old = entries.put(key, value)
        while (entries.size > max) entries.remove(entries.keys.first())
        return old
    }

    @Synchronized fun remove(key: K): V? = entries.remove(key)
    @Synchronized fun evictAll() = entries.clear()
    @Synchronized fun size() = entries.size
}
