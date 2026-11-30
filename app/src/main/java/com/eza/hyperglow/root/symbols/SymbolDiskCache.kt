package com.eza.hyperglow.root.symbols

import com.eza.hyperglow.BuildConfig
import com.eza.hyperglow.root.platform.HookLogger
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal data class ApkStamp(
    val path: String,
    val lastModified: Long,
    val length: Long
) {
    fun wireToken(): String = "$path|$lastModified|$length"
}

internal enum class DiskSymbolKind(val code: String) {
    CLASS("C"),
    METHOD("M"),
    FIELD("F"),
    INTERFACE_METHOD("P");

    companion object {
        fun fromCode(code: String): DiskSymbolKind? = entries.firstOrNull { it.code == code }
    }
}

internal sealed class DiskCacheEntry {
    data class Hit(val payload: String) : DiskCacheEntry()
    object Miss : DiskCacheEntry()
}

internal fun classpathStampOf(stamps: List<ApkStamp>): String {
    if (stamps.isEmpty()) return ""
    if (stamps.any { it.length <= 0L }) return ""
    return stamps.sortedBy { it.path }.joinToString(";") { it.wireToken() }
}

/**
 * Version-keyed persistent cache for DexKit-resolved symbols and confirmed permanent misses.
 *
 * Keyed by schema version, module version code, and each APK's path, lastModified, and length.
 * Runs in memory until a writable host cache directory arrives, then merges and flushes atomically.
 * Any version mismatch or file corruption discards the stale file without throwing.
 */
internal class SymbolDiskCache(
    private val moduleVersionCode: Int = BuildConfig.VERSION_CODE,
    private val fileName: String = DEFAULT_FILE_NAME
) {
    private data class CacheKey(
        val classpathStamp: String,
        val kind: DiskSymbolKind,
        val requestKey: String
    )

    private var cacheFile: File? = null
    private var loadedFromDisk = false
    private var dirty = false
    private var batchDepth = 0
    private val entries = LinkedHashMap<CacheKey, DiskCacheEntry>()

    @Synchronized
    fun attachDirectory(directory: File) {
        val target = File(directory, fileName)
        if (cacheFile == target && loadedFromDisk) return
        cacheFile = target
        val diskEntries = loadFromDiskLocked(target)
        val preContext = LinkedHashMap(entries)
        entries.clear()
        entries.putAll(diskEntries)
        if (preContext.isNotEmpty()) {
            var mergedChange = false
            for ((key, entry) in preContext) {
                val existing = entries[key]
                // Never clobber a persisted positive hit with a pre-context buffered miss.
                if (entry is DiskCacheEntry.Miss && existing is DiskCacheEntry.Hit) continue
                if (existing != entry) {
                    entries[key] = entry
                    mergedChange = true
                }
            }
            trimToCapLocked()
            if (mergedChange) dirty = true
        }
        loadedFromDisk = true
        if (dirty && batchDepth == 0) flushLocked()
    }

    @Synchronized
    fun beginBatch() {
        batchDepth += 1
    }

    @Synchronized
    fun endBatch() {
        if (batchDepth <= 0) return
        batchDepth -= 1
        if (batchDepth == 0 && dirty && cacheFile != null) {
            flushLocked()
        }
    }

    @Synchronized
    fun read(
        classpathStamp: String,
        kind: DiskSymbolKind,
        requestKey: String
    ): DiskCacheEntry? {
        if (classpathStamp.isEmpty()) return null
        return entries[CacheKey(classpathStamp, kind, requestKey)]
    }

    @Synchronized
    fun write(
        classpathStamp: String,
        kind: DiskSymbolKind,
        requestKey: String,
        entry: DiskCacheEntry
    ) {
        if (classpathStamp.isEmpty()) return
        val key = CacheKey(classpathStamp, kind, requestKey)
        if (entries[key] == entry) return
        entries[key] = entry
        trimToCapLocked()
        dirty = true
        if (batchDepth == 0 && cacheFile != null) {
            flushLocked()
        }
    }

    @Synchronized
    fun remove(
        classpathStamp: String,
        kind: DiskSymbolKind,
        requestKey: String
    ) {
        if (classpathStamp.isEmpty()) return
        if (entries.remove(CacheKey(classpathStamp, kind, requestKey)) != null) {
            dirty = true
            if (batchDepth == 0 && cacheFile != null) {
                flushLocked()
            }
        }
    }

    @Synchronized
    fun clearMemory() {
        entries.clear()
        cacheFile = null
        loadedFromDisk = false
        dirty = false
        batchDepth = 0
    }

    @Synchronized
    internal fun entryCount(): Int = entries.size

    private fun trimToCapLocked() {
        while (entries.size > MAX_ENTRIES) {
            val oldest = entries.entries.iterator().next().key
            entries.remove(oldest)
        }
    }

    private fun loadFromDiskLocked(file: File): LinkedHashMap<CacheKey, DiskCacheEntry> {
        val loaded = LinkedHashMap<CacheKey, DiskCacheEntry>()
        if (!file.isFile) return loaded
        val size = file.length()
        if (size <= 0L || size > MAX_FILE_BYTES) {
            discardCorruptFile(file, "unexpected size=$size")
            return loaded
        }
        return try {
            val lines = file.readLines(Charsets.UTF_8)
            val expectedHeader = "$HEADER_MAGIC\tv$SCHEMA_VERSION\t$moduleVersionCode"
            if (lines.isEmpty() || lines.first() != expectedHeader) {
                // Module update, schema bump, or corrupt header: drop stale cache cleanly.
                runCatching { file.delete() }
                return loaded
            }
            for (index in 1 until lines.size) {
                val line = lines[index]
                if (line.isEmpty()) continue
                val parts = line.split('\t')
                if (parts.size != 5) {
                    discardCorruptFile(file, "bad columns at line=${index + 1}")
                    return LinkedHashMap()
                }
                val stamp = unescape(parts[0])
                val kind = DiskSymbolKind.fromCode(parts[1])
                val requestKey = unescape(parts[2])
                val status = parts[3]
                val payload = unescape(parts[4])
                if (stamp == null || stamp.isEmpty() || kind == null ||
                    requestKey == null || requestKey.isEmpty() || payload == null
                ) {
                    discardCorruptFile(file, "malformed fields at line=${index + 1}")
                    return LinkedHashMap()
                }
                val entry = when (status) {
                    STATUS_HIT -> {
                        if (payload.isEmpty()) {
                            discardCorruptFile(file, "empty hit payload at line=${index + 1}")
                            return LinkedHashMap()
                        }
                        DiskCacheEntry.Hit(payload)
                    }
                    STATUS_MISS -> DiskCacheEntry.Miss
                    else -> {
                        discardCorruptFile(file, "unknown status at line=${index + 1}")
                        return LinkedHashMap()
                    }
                }
                loaded[CacheKey(stamp, kind, requestKey)] = entry
                if (loaded.size >= MAX_ENTRIES) break
            }
            loaded
        } catch (error: Exception) {
            discardCorruptFile(file, "read error=${error.javaClass.simpleName}")
            LinkedHashMap()
        }
    }

    private fun flushLocked() {
        val target = cacheFile ?: return
        val parent = target.parentFile
        if (parent != null && !parent.exists()) {
            runCatching { parent.mkdirs() }
        }
        val tmp = File(parent ?: target.absoluteFile.parentFile, "${target.name}.tmp")
        try {
            var content = encodeEntriesLocked()
            while (content.toByteArray(Charsets.UTF_8).size > MAX_FILE_BYTES && entries.isNotEmpty()) {
                val oldest = entries.entries.iterator().next().key
                entries.remove(oldest)
                content = encodeEntriesLocked()
            }
            tmp.writeText(content, Charsets.UTF_8)
            val moved = runCatching {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
                true
            }.recoverCatching {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                true
            }.getOrElse { tmp.renameTo(target) }
            if (moved) {
                dirty = false
            } else {
                runCatching { tmp.delete() }
                runCatching {
                    HookLogger.w(TAG, "symbol disk cache rename failed path=${target.absolutePath}")
                }
            }
        } catch (error: Exception) {
            runCatching { tmp.delete() }
            runCatching { HookLogger.w(TAG, "symbol disk cache write failed", error) }
        }
    }

    private fun encodeEntriesLocked(): String = buildString {
        append(HEADER_MAGIC).append('\t')
            .append('v').append(SCHEMA_VERSION).append('\t')
            .append(moduleVersionCode).append('\n')
        for ((key, value) in entries) {
            append(escape(key.classpathStamp)).append('\t')
            append(key.kind.code).append('\t')
            append(escape(key.requestKey)).append('\t')
            when (value) {
                is DiskCacheEntry.Hit -> {
                    append(STATUS_HIT).append('\t')
                    append(escape(value.payload)).append('\n')
                }
                DiskCacheEntry.Miss -> {
                    append(STATUS_MISS).append('\t').append('\n')
                }
            }
        }
    }

    private fun discardCorruptFile(file: File, reason: String) {
        runCatching { HookLogger.w(TAG, "discarding corrupt symbol disk cache ($reason)") }
        runCatching { file.delete() }
    }

    companion object {
        private const val TAG = "SymbolDiskCache"
        internal const val DEFAULT_FILE_NAME = "hyperglow_symbol_cache.v1.tsv"
        internal const val HEADER_MAGIC = "HYPERGLOW_SYM_CACHE"
        internal const val SCHEMA_VERSION = 1
        private const val STATUS_HIT = "H"
        private const val STATUS_MISS = "M"
        private const val MAX_ENTRIES = 512
        private const val MAX_FILE_BYTES = 512 * 1024L

        internal fun escape(raw: String): String = buildString(raw.length) {
            for (ch in raw) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '\t' -> append("\\t")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    else -> append(ch)
                }
            }
        }

        internal fun unescape(encoded: String): String? = buildString(encoded.length) {
            var i = 0
            while (i < encoded.length) {
                val ch = encoded[i]
                if (ch == '\\') {
                    if (i + 1 >= encoded.length) return null
                    when (encoded[i + 1]) {
                        '\\' -> append('\\')
                        't' -> append('\t')
                        'n' -> append('\n')
                        'r' -> append('\r')
                        else -> return null
                    }
                    i += 2
                } else {
                    append(ch)
                    i += 1
                }
            }
        }
    }
}
