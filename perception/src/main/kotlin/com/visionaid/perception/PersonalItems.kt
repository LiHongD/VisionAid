package com.visionaid.perception

import kotlin.math.sqrt

/** Foreground image is borrowed for the duration of embed(). The output buffer belongs to the caller. */
interface ImageEmbedder<in Image> : AutoCloseable {
    val dimensions: Int
    val modelId: String
    fun embed(image: Image, crop: BoundingBox, output: FloatArray): Boolean
}

data class PersonalItem(
    val id: String,
    val name: String,
    val createdAt: Long,
    val modelId: String,
    val templates: List<FloatArray>,
    val thumbnail: ByteArray,
)

interface PersonalItemRepository {
    suspend fun list(): List<PersonalItem>
    suspend fun save(item: PersonalItem)
    suspend fun delete(id: String)
}

object EmbeddingVectors {
    fun normalize(vector: FloatArray): Boolean {
        var sum = 0.0
        for (value in vector) sum += value.toDouble() * value
        if (!sum.isFinite() || sum <= 1e-12) return false
        val multiplier = 1.0 / sqrt(sum)
        for (i in vector.indices) vector[i] = (vector[i] * multiplier).toFloat()
        return true
    }

    /** Dot product of normalized vectors. */
    fun cosine(a: FloatArray, b: FloatArray): Float {
        require(a.size == b.size && a.isNotEmpty())
        var score = 0f
        for (i in a.indices) score += a[i] * b[i]
        return score.coerceIn(-1f, 1f)
    }
}

class PersonalEnrollment(
    private val dimensions: Int,
    private val maxTemplates: Int,
    private val duplicateSimilarity: Float,
) {
    private val templates = ArrayList<FloatArray>(maxTemplates)
    val count: Int get() = templates.size

    /** The caller may reuse the input buffer immediately after this method returns. */
    fun offer(normalized: FloatArray): Boolean {
        if (normalized.size != dimensions || count >= maxTemplates || normalized.any { !it.isFinite() }) return false
        val unit = normalized.copyOf()
        if (!EmbeddingVectors.normalize(unit)) return false
        if (templates.any { EmbeddingVectors.cosine(it, unit) > duplicateSimilarity }) return false
        templates.add(unit)
        return true
    }

    fun snapshot(): List<FloatArray> = templates.map { it.copyOf() }
}
