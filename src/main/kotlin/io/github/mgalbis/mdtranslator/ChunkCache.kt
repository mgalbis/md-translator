package io.github.mgalbis.mdtranslator

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * LRU cache of translated chunks. Keys are SHA-256 of endpoint+model+language+text.
 * With a [file], it survives IDE restarts ([flush] writes it atomically).
 */
class ChunkCache(private val max: Int = 2000, private val file: Path? = null) {
    private val map = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > max
    }
    private var dirty = false

    init {
        if (file != null && Files.isRegularFile(file)) runCatching {
            val type = object : TypeToken<LinkedHashMap<String, String>>() {}.type
            Gson().fromJson<LinkedHashMap<String, String>>(Files.readString(file), type)
                ?.forEach { (k, v) -> map[k] = v }
        }
    }

    fun key(scope: String, lang: String, chunk: String): String =
        MessageDigest.getInstance("SHA-256").digest("$scope\u0000$lang\u0000$chunk".toByteArray())
            .joinToString("") { "%02x".format(it) }

    @Synchronized fun get(k: String): String? = map[k]
    @Synchronized fun put(k: String, v: String) { map[k] = v; dirty = true }

    @Synchronized fun clear() {
        map.clear(); dirty = false
        file?.let { runCatching { Files.deleteIfExists(it) } }
    }

    @Synchronized fun flush() {
        val f = file
        if (f == null || !dirty) return
        runCatching {
            Files.createDirectories(f.parent)
            val tmp = f.resolveSibling(f.fileName.toString() + ".tmp")
            Files.writeString(tmp, Gson().toJson(map))
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING)
            dirty = false
        }
    }
}
