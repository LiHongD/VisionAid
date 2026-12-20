package com.visionaid.assist.phone.personal

import android.content.Context
import android.util.AtomicFile
import android.util.Base64
import com.visionaid.perception.EmbeddingVectors
import com.visionaid.perception.PersonalItem
import com.visionaid.perception.PersonalItemRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One private, non-backed-up atomic file. A replacement is visible only after a successful write. */
internal class AndroidPersonalItemRepository(context: Context) : PersonalItemRepository {
    private val file = AtomicFile(File(context.noBackupFilesDir, "personal-items-v1.json"))
    private val mutex = Mutex()

    override suspend fun list(): List<PersonalItem> = withContext(Dispatchers.IO) { mutex.withLock { read() } }

    override suspend fun save(item: PersonalItem) = withContext(Dispatchers.IO) {
        mutex.withLock {
            validate(item)
            val result = read().filterNot { it.id == item.id } + item
            require(result.size <= PersonalSearchConfig.MAX_LIBRARY_ITEMS) { "物品库已满" }
            write(result)
        }
    }

    override suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock { write(read().filterNot { it.id == id }) }
    }

    private fun read(): List<PersonalItem> {
        val bytes = try {
            file.readFully()
        } catch (e: java.io.FileNotFoundException) {
            if (!file.baseFile.exists()) return emptyList()
            throw e
        }
        val root = JSONObject(bytes.toString(Charsets.UTF_8))
        require(root.getInt("version") == 1) { "物品库版本不兼容" }
        val items = root.getJSONArray("items")
        return List(items.length()) { i ->
            val row = items.getJSONObject(i)
            val vectors = row.getJSONArray("templates")
            PersonalItem(row.getString("id"), row.getString("name"), row.getLong("createdAt"), row.getString("model"),
                List(vectors.length()) { v ->
                    val arr = vectors.getJSONArray(v)
                    FloatArray(arr.length()) { arr.getDouble(it).toFloat() }.also { require(EmbeddingVectors.normalize(it)) }
                }, Base64.decode(row.getString("thumbnail"), Base64.NO_WRAP)).also(::validate)
        }.sortedByDescending { it.createdAt }
    }

    private fun validate(item: PersonalItem) {
        require(item.id.isNotBlank() && item.modelId.length == 64)
        require(item.name.isNotBlank() && item.name.length <= PersonalSearchConfig.MAX_NAME_LENGTH)
        require(item.thumbnail.size in 1..PersonalSearchConfig.THUMB_MAX_BYTES)
        require(item.templates.size in PersonalSearchConfig.MIN_TEMPLATES..PersonalSearchConfig.MAX_TEMPLATES)
        val dimensions = item.templates.first().size
        require(dimensions in 2..2048 && item.templates.all { it.size == dimensions && it.all(Float::isFinite) })
    }

    private fun write(items: List<PersonalItem>) {
        val rows = JSONArray()
        for (item in items) {
            val vectors = JSONArray()
            for (array in item.templates) {
                val vector = JSONArray()
                for (value in array) vector.put(value.toDouble())
                vectors.put(vector)
            }
            rows.put(JSONObject().put("id", item.id).put("name", item.name).put("createdAt", item.createdAt)
                .put("model", item.modelId).put("templates", vectors)
                .put("thumbnail", Base64.encodeToString(item.thumbnail, Base64.NO_WRAP)))
        }
        val stream = file.startWrite()
        try {
            stream.write(JSONObject().put("version", 1).put("items", rows).toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (e: Throwable) {
            file.failWrite(stream)
            throw e
        }
    }
}
