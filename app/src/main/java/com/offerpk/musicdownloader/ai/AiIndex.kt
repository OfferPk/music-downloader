package com.offerpk.musicdownloader.ai

import android.content.Context
import com.offerpk.musicdownloader.data.ContentCategory
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * GitHub AI index (v3.64): a public metadata-only list in
 * the repo (name, artist, source search, category, score,
 * date). Copyright audio is NEVER in the repo — the app
 * fetches the index, caches it on the phone so the list
 * works offline, and audio downloads on the phone through
 * the normal engine only when the user taps Download.
 *
 * Categories stay separate: each Library section shows only
 * its own index entries. Deleting an index entry writes a
 * local tombstone, so it never returns even after the next
 * fetch. The user's own liked list is never uploaded.
 */
data class AiIndexEntry(
    val name: String,
    val artist: String,
    val source: String,
    val category: ContentCategory,
    val score: Int,
    val date: String,
) {
    val key: String get() = keyOf(name, artist, category)

    companion object {
        fun keyOf(
            name: String,
            artist: String,
            category: ContentCategory,
        ): String = "${category.name}|${name.trim().lowercase()}|" +
            artist.trim().lowercase()
    }
}

object AiIndexPolicy {

    const val INDEX_URL =
        "https://raw.githubusercontent.com/OfferPk/" +
            "music-downloader/main/ai-index.json"

    fun parse(text: String): List<AiIndexEntry> {
        val root = runCatching { JSONObject(text) }.getOrNull()
            ?: return emptyList()
        val array = root.optJSONArray("entries") ?: JSONArray()
        return buildList {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val name = obj.optString("name").trim()
                val artist = obj.optString("artist").trim()
                val source = obj.optString("source").trim()
                    .ifBlank { "$name $artist".trim() }
                if (name.isBlank() || source.isBlank()) continue
                add(
                    AiIndexEntry(
                        name = name.take(160),
                        artist = artist.take(120),
                        source = source.take(160),
                        category = ContentCategory.fromName(
                            obj.optString("category"),
                        ),
                        score = obj.optInt("score").coerceIn(0, 100),
                        date = obj.optString("date").trim().take(20),
                    ),
                )
            }
        }.distinctBy { it.key }
            .sortedWith(
                compareByDescending<AiIndexEntry> { it.score }
                    .thenByDescending { it.date },
            )
    }

    /** One category only, tombstones never return. */
    fun visible(
        entries: List<AiIndexEntry>,
        category: ContentCategory,
        deletedKeys: Set<String>,
    ): List<AiIndexEntry> = entries.filter {
        it.category == category && it.key !in deletedKeys
    }
}

class AiIndexStore(context: Context) {

    private val dir = File(context.filesDir, "ai")
    private val cacheFile: File get() = File(dir, "ai-index-cache.json")
    private val deletedFile: File
        get() = File(dir, "ai-index-deleted.json")

    /** Cached list for offline use; empty before first fetch. */
    fun cached(): List<AiIndexEntry> {
        val text = runCatching {
            if (cacheFile.isFile) cacheFile.readText() else null
        }.getOrNull() ?: return emptyList()
        return AiIndexPolicy.parse(text)
    }

    fun deletedKeys(): Set<String> {
        val text = runCatching {
            if (deletedFile.isFile) deletedFile.readText() else null
        }.getOrNull() ?: return emptySet()
        return runCatching {
            val array = JSONObject(text).optJSONArray("keys")
                ?: JSONArray()
            buildSet {
                for (i in 0 until array.length()) {
                    array.optString(i).takeIf { it.isNotBlank() }
                        ?.let { add(it) }
                }
            }
        }.getOrDefault(emptySet())
    }

    /** Delete from the index on this phone; never returns. */
    fun delete(entry: AiIndexEntry) {
        val keys = deletedKeys() + entry.key
        runCatching {
            dir.mkdirs()
            deletedFile.writeText(
                JSONObject().put(
                    "keys",
                    JSONArray().apply { keys.forEach { put(it) } },
                ).toString(),
            )
        }
    }

    /**
     * Fetch the public index and cache it. On any failure
     * the cached list is returned, so offline still works.
     */
    suspend fun fetchOrCache(): List<AiIndexEntry> =
        withContext(Dispatchers.IO) {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(AiIndexPolicy.INDEX_URL)
                    .openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    setRequestProperty("Accept", "application/json")
                }
                if (connection.responseCode != 200) {
                    return@withContext cached()
                }
                val text = connection.inputStream
                    .bufferedReader().use { it.readText() }
                    .take(512 * 1024)
                val parsed = AiIndexPolicy.parse(text)
                if (parsed.isEmpty()) return@withContext cached()
                runCatching {
                    dir.mkdirs()
                    val tmp = File(dir, "ai-index-cache.json.tmp")
                    tmp.writeText(text)
                    if (!tmp.renameTo(cacheFile)) tmp.delete()
                }
                parsed
            } catch (_: Exception) {
                cached()
            } finally {
                connection?.disconnect()
            }
        }
}
