package com.example.music

/**
 * Bounded, synchronized in-memory TTL cache (LRU eviction order) for music
 * discovery calls such as search pages, suggestions, explore shelves, trending
 * lists, and artist details.
 */
class MusicMemoryCache<V>(
    private val maxEntries: Int = 64,
    private val ttlMs: Long = 10 * 60_000L,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private data class Entry<V>(val value: V, val storedAtMs: Long)

    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry<V>>(16, 0.75f, true)

    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
        require(ttlMs > 0L) { "ttlMs must be positive" }
    }

    fun get(key: String): V? = synchronized(lock) {
        val entry = entries[key] ?: return null
        if (isExpired(entry, clock())) {
            entries.remove(key)
            return null
        }
        return entry.value
    }

    fun put(key: String, value: V) = synchronized(lock) {
        val now = clock()
        // Drop expired items first so live entries are not evicted needlessly.
        val iter = entries.entries.iterator()
        while (iter.hasNext()) {
            if (isExpired(iter.next().value, now)) iter.remove()
        }
        entries.remove(key)
        while (entries.size >= maxEntries) {
            val eldest = entries.entries.iterator()
            if (eldest.hasNext()) {
                eldest.next()
                eldest.remove()
            } else break
        }
        entries[key] = Entry(value, now)
    }

    fun remove(key: String) = synchronized(lock) {
        entries.remove(key)
        Unit
    }

    fun clear() = synchronized(lock) {
        entries.clear()
    }

    fun size(): Int = synchronized(lock) {
        val now = clock()
        val iter = entries.entries.iterator()
        while (iter.hasNext()) {
            if (isExpired(iter.next().value, now)) iter.remove()
        }
        entries.size
    }

    private fun isExpired(entry: Entry<V>, nowMs: Long): Boolean =
        nowMs - entry.storedAtMs >= ttlMs
}
