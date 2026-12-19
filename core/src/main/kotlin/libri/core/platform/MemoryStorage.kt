package libri.core.platform

import libri.core.util.Json
import java.util.TreeMap

/**
 * Storage in memory, for tests. Records are kept as JSON text, as the database keeps them, so a read
 * gives a fresh copy in the database's shapes (numbers as Double). Calls may come from several threads.
 */
class MemoryStorage : Storage {
    private val stores = HashMap<String, TreeMap<String, String>>()

    private fun records(store: String): TreeMap<String, String> = stores.getOrPut(store) { TreeMap() }

    private fun copies(store: String, prefix: String = ""): List<Pair<String, Any?>> =
        records(store).entries.filter { it.key.startsWith(prefix) }.map { it.key to Json.parse(it.value) }

    @Synchronized
    override fun get(store: String, key: String): Any? = records(store)[key]?.let { Json.parse(it) }

    @Synchronized
    override fun put(store: String, key: String, value: Any?) {
        records(store)[key] = Json.write(value)
    }

    @Synchronized
    override fun putMany(store: String, entries: List<Pair<String, Any?>>) {
        for ((key, value) in entries) records(store)[key] = Json.write(value)
    }

    @Synchronized
    override fun delete(store: String, key: String) {
        records(store).remove(key)
    }

    @Synchronized
    override fun deletePrefix(store: String, prefix: String) {
        records(store).keys.removeAll { it.startsWith(prefix) }
    }

    @Synchronized
    override fun keys(store: String): List<String> = records(store).keys.toList()

    @Synchronized
    override fun entries(store: String): List<Pair<String, Any?>> = copies(store)

    @Synchronized
    override fun all(store: String, prefix: String): List<Any?> = copies(store, prefix).map { it.second }
}
