package com.whitebear.emby.core.net

import java.io.File
import java.security.MessageDigest

/**
 * Read-through cache for Emby list/detail documents: a 64-entry in-memory LRU in front of one file per
 * request URL under `cacheDir/emby-http`, both bounded by the same TTL (5 minutes by default).
 *
 * The key is the complete request URL. It already carries scheme/host/port, the user id and every
 * paging, sort and filter parameter, so two different lists can never collide and switching servers
 * (or accounts on one server) can never show one library's rows to another.
 *
 * Expiry is a hard miss: an expired body is never returned, the caller simply re-requests. That is what
 * keeps the UI from ever showing stale-beyond-TTL data.
 *
 * Nothing here throws: an unreadable/broken disk entry is a cache miss, never a failed request.
 *
 * [dir] is null when the process has no cache directory (JVM unit tests); the cache then stays in memory
 * and every disk operation is a no-op.
 */
internal class ResponseCache(
    private val dir: File?,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Entry(val body: String, val storedAt: Long)

    private val lock = Any()

    /** accessOrder = true makes [get] a recency touch, which is exactly what LRU eviction needs. */
    private val memory = object : LinkedHashMap<String, Entry>(maxEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>): Boolean =
            size > maxEntries
    }

    /** The body for [url] while it is fresh; null on a miss. An expired entry is dropped on the way out. */
    fun get(url: String): String? {
        val entry = synchronized(lock) { memory[url] } ?: readDisk(url) ?: return null
        if (isFresh(entry.storedAt)) return entry.body
        forget(url)
        return null
    }

    fun put(url: String, body: String) {
        val entry = Entry(body, clock())
        synchronized(lock) { memory[url] = entry }
        writeDisk(url, entry)
    }

    /** Drops every entry, memory and disk. Used on logout and after any play-state mutation. */
    fun clear() {
        synchronized(lock) { memory.clear() }
        val dir = dir ?: return
        runCatching { dir.listFiles()?.forEach { it.delete() } }
    }

    /** In-memory entry count; entries that exist only on disk are not counted. */
    fun size(): Int = synchronized(lock) { memory.size }

    // ------------------------------------------------------------------ internals

    /** Clock-skew safe: a timestamp from the future counts as fresh rather than as garbage. */
    private fun isFresh(storedAt: Long): Boolean = clock() - storedAt < ttlMs

    private fun forget(url: String) {
        synchronized(lock) { memory.remove(url) }
        runCatching { fileFor(url)?.delete() }
    }

    private fun fileFor(url: String): File? {
        val dir = dir ?: return null
        return File(dir, sha256(url) + FILE_SUFFIX)
    }

    /**
     * One file per URL: `<timestamp>\n<url>\n<body>`, UTF-8.
     *
     * The timestamp comes first so an entry can be rejected without decoding the body; the URL is kept so
     * a file is self-describing (and a hash collision can never serve the wrong document).
     */
    private fun readDisk(url: String): Entry? {
        val file = fileFor(url) ?: return null
        val raw = runCatching { if (file.isFile) file.readText(Charsets.UTF_8) else null }.getOrNull()
            ?: return null
        val stampEnd = raw.indexOf('\n')
        if (stampEnd <= 0) return null
        val urlEnd = raw.indexOf('\n', stampEnd + 1)
        if (urlEnd < 0) return null
        if (raw.substring(stampEnd + 1, urlEnd) != url) return null
        val storedAt = raw.substring(0, stampEnd).toLongOrNull() ?: return null
        val entry = Entry(raw.substring(urlEnd + 1), storedAt)
        // Warm the memory tier so a cold start pays for one disk read per list, not one per recomposition.
        if (isFresh(storedAt)) synchronized(lock) { memory[url] = entry }
        return entry
    }

    private fun writeDisk(url: String, entry: Entry) {
        val file = fileFor(url) ?: return
        runCatching {
            val parent = file.parentFile ?: return
            parent.mkdirs()
            // Write beside the target and rename, so a kill mid-write can never leave a half body behind.
            // A unique temp name keeps two concurrent readers from fighting over the same staging file.
            val temp = File.createTempFile("resp", TEMP_SUFFIX, parent)
            temp.writeText("${entry.storedAt}\n$url\n${entry.body}", Charsets.UTF_8)
            if (file.exists()) file.delete()
            if (!temp.renameTo(file)) temp.delete()
        }
    }

    private fun sha256(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { byte -> (byte.toInt() and 0xFF).toString(16).padStart(2, '0') }
    }

    internal companion object {
        const val DEFAULT_MAX_ENTRIES = 64
        const val DEFAULT_TTL_MS = 5 * 60 * 1000L
        const val DIR_NAME = "emby-http"

        private const val FILE_SUFFIX = ".resp"
        private const val TEMP_SUFFIX = ".tmp"

        /** `<cacheDir>/emby-http`, the one place the directory name is spelled out. */
        fun directoryFor(cacheRoot: File?): File? = cacheRoot?.let { File(it, DIR_NAME) }
    }
}
