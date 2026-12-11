package app.luna.chess.llm

import java.security.MessageDigest

/**
 * LRU of evaluated prefix states (spec 2.4 "Prefix reuse"). Keys are the SHA-256 of the rendered prefix text,
 * so the three level prefixes (system prompt + worked examples) become three entries without the runtime
 * knowing about levels, and any prompt change invalidates its entry. [release] frees a native state blob when
 * an entry is evicted, replaced or cleared. Not thread-safe: used only on the runtime's LLM thread.
 */
class PrefixCache<T : Any>(private val capacity: Int = 3, private val release: (T) -> Unit) {
    private val map = LinkedHashMap<String, T>(capacity + 1, 0.75f, true)

    val size: Int get() = map.size
    val keys: List<String> get() = map.keys.toList()

    fun get(key: String): T? = map[key]

    fun put(key: String, value: T) {
        map.put(key, value)?.let { if (it !== value) release(it) }
        while (map.size > capacity) {
            val eldest = map.entries.iterator().next()
            map.remove(eldest.key)
            release(eldest.value)
        }
    }

    fun remove(key: String) {
        map.remove(key)?.let(release)
    }

    fun clear() {
        val values = map.values.toList()
        map.clear()
        values.forEach(release)
    }

    companion object {
        fun keyOf(prefixText: String): String =
            MessageDigest.getInstance("SHA-256").digest(prefixText.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
