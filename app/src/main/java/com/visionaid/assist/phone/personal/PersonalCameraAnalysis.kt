package com.visionaid.assist.phone.personal

import android.content.Context
import android.os.SystemClock
import com.visionaid.assist.phone.perception.CameraXFrame
import com.visionaid.assist.phone.perception.PrivateFrameAnalyzer
import com.visionaid.assist.phone.perception.TfliteObstacleDetector
import com.visionaid.decision.PersonalFrameBudget
import com.visionaid.decision.PersonalItemMatcher
import com.visionaid.decision.PersonalLock
import com.visionaid.decision.PersonalMatch
import com.visionaid.decision.PersonalSearchEngine
import com.visionaid.perception.BoundingBox
import com.visionaid.perception.ForegroundCropSelector
import com.visionaid.perception.FrameQuality
import com.visionaid.perception.PersonalEnrollment
import com.visionaid.perception.PersonalItem
import java.io.FileNotFoundException
import kotlin.math.max

internal data class PersonalAnalysisUpdate(
    val quality: FrameQuality,
    val atMs: Long,
    val samples: Int = 0,
    val match: PersonalLock? = null,
    val hand: BoundingBox? = null,
    val bestScore: Float? = null,
    val candidates: Int = 0,
    val embeddingMs: Float = 0f,
    val totalMs: Float = 0f,
    val budget: Int = 0,
    val frameWidth: Int = 0,
    val frameHeight: Int = 0,
    val failure: String? = null,
)

/** Each camera session owns one instance, and never lets a bitmap escape its worker. */
internal class PersonalCameraAnalysis(
    private val context: Context,
    private val detectorProvider: () -> TfliteObstacleDetector,
    private val item: PersonalItem?,
    private val publish: (PersonalAnalysisUpdate) -> Unit,
) : PrivateFrameAnalyzer {
    private val config = PersonalSearchConfig
    private val crops = ForegroundCropSelector(config.MAX_ENROLL_BOX_AREA, config.MAX_SEARCH_BOX_AREA,
        config.CROP_MARGIN, config.CENTER_ENROLL, config.CENTER_SEARCH, config.SIDE_OFFSET)
    private val lockEngine = PersonalSearchEngine(config.MATCH_THRESHOLD, config.LOCK_FRAMES, config.KEEP_FRAMES, config.LOCK_IOU)
    private val budget = PersonalFrameBudget(config.NORMAL_BUDGET, config.REDUCED_BUDGET, config.LATENCY_WINDOW,
        config.LATENCY_LIMIT_MS, config.LATENCY_RECOVERY_MS)
    private val matcher = item?.let { PersonalItemMatcher(it.templates) }
    private var embedder: TfliteImageEmbedder? = null
    private var vector = FloatArray(0)
    private var recording: PersonalEnrollment? = null
    private var thumbnail: ByteArray? = null
    private var modelId: String? = null
    private var lastSampleMs: Long? = null
    private var lastSearchFrameMs: Long? = null
    private var freshLock: PersonalLock? = null
    private var stopped = false

    @Synchronized
    override fun analyze(frame: CameraXFrame, quality: FrameQuality) {
        if (stopped) return
        val start = SystemClock.elapsedRealtimeNanos()
        val now = start / 1_000_000L
        val enroll = item == null
        val samples = recording?.count ?: 0
        if (!enroll) {
            if (lastSearchFrameMs?.let { now - it > config.MAX_FRAME_AGE_MS } == true) {
                lockEngine.reset()
                freshLock = null
            }
            lastSearchFrameMs = now
        }
        if (quality != FrameQuality.GOOD) {
            freshLock = null
            lockEngine.reset()
            publish(PersonalAnalysisUpdate(quality, now, samples = samples))
            return
        }
        if (enroll && (samples >= config.MAX_TEMPLATES || lastSampleMs?.let { now - it < config.SAMPLE_INTERVAL_MS } == true)) return
        if (enroll) lastSampleMs = now
        try {
            val model = embedder ?: TfliteImageEmbedder(context).also {
                embedder = it
                modelId = it.modelId
                vector = FloatArray(it.dimensions)
                if (enroll) recording = PersonalEnrollment(it.dimensions, config.MAX_TEMPLATES, config.ENROLL_DUPLICATE)
            }
            if (item != null && (item.modelId != model.modelId || item.templates.first().size != model.dimensions)) {
                fail(quality, now, "特征模型已更换，请重新录入这个物品。")
                return
            }
            val bitmap = frame.toRawBitmap() ?: return
            try {
                val swap = frame.rotationDegrees == 90 || frame.rotationDegrees == 270
                val image = EmbedderFrame(bitmap, frame.rotationDegrees,
                    if (swap) bitmap.height else bitmap.width, if (swap) bitmap.width else bitmap.height)
                val allowHand = !enroll && freshLock?.match?.detectedObject?.area?.let { it >= config.CLOSE_IMAGE_AREA } == true
                val regions = runCatching {
                    detectorProvider().personalProposals(bitmap, frame.rotationDegrees, config.PROPOSAL_CONFIDENCE,
                        allowHand, config.PROPOSAL_SCAN_LIMIT, config.PROPOSAL_NMS_IOU)
                }.getOrDefault(emptyList())
                val embeddingStart = SystemClock.elapsedRealtimeNanos()
                if (enroll) {
                    val crop = crops.enrollment(regions, image.uprightWidth, image.uprightHeight)
                    if (model.embed(image, crop, vector) && recording!!.offer(vector) && thumbnail == null) thumbnail = model.thumbnail()
                    publish(PersonalAnalysisUpdate(quality, now, samples = recording!!.count,
                        embeddingMs = elapsed(embeddingStart), totalMs = elapsed(start)))
                } else {
                    val candidates = crops.search(regions, image.uprightWidth, image.uprightHeight,
                        config.MAX_DETECTOR_CANDIDATES, budget.limit)
                    var best: PersonalMatch? = null
                    for (crop in candidates) {
                        if (!model.embed(image, crop.bounds, vector)) continue
                        val score = matcher!!.score(vector)
                        if (score > (best?.score ?: -2f)) best = PersonalMatch(crop.bounds, score, crop.detectedObject)
                    }
                    val lock = lockEngine.update(best)
                    freshLock = lock?.takeIf { it.fresh }
                    val hand = if (allowHand && lock?.fresh == true &&
                        lock.match.detectedObject?.area?.let { it >= config.CLOSE_IMAGE_AREA } == true) {
                        regions.filter { it.rawLabel.equals("human hand", true) && it.confidence >= config.HAND_CONFIDENCE }
                            .singleOrNull()?.box
                    } else null
                    val total = elapsed(start)
                    val frameBudget = budget.limit
                    budget.record(total)
                    publish(PersonalAnalysisUpdate(quality, now, match = lock, hand = hand, bestScore = best?.score,
                        candidates = candidates.size, embeddingMs = elapsed(embeddingStart), totalMs = total,
                        budget = frameBudget, frameWidth = image.uprightWidth, frameHeight = image.uprightHeight))
                }
            } finally {
                bitmap.recycle()
            }
        } catch (_: FileNotFoundException) {
            fail(quality, now, "找不到寻物模型。返回后可继续实时避障。")
        } catch (e: Exception) {
            fail(quality, now, "寻物特征处理失败，请返回避障后重试。")
            android.util.Log.w("VisionAidPersonal", "private analysis unavailable", e)
        } catch (e: LinkageError) {
            fail(quality, now, "此设备无法载入寻物模型。")
            android.util.Log.w("VisionAidPersonal", "private runtime unavailable", e)
        }
    }

    @Synchronized
    fun complete(id: String, name: String, createdAt: Long): PersonalItem? {
        stopped = true
        val templates = recording?.snapshot() ?: return null
        if (templates.size < config.MIN_TEMPLATES) return null
        return PersonalItem(id, name, createdAt, modelId ?: return null, templates, thumbnail ?: return null)
    }

    private fun fail(quality: FrameQuality, now: Long, message: String) {
        stopped = true
        publish(PersonalAnalysisUpdate(quality, now, failure = message))
    }

    private fun elapsed(start: Long): Float = max(0f, (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000f)

    @Synchronized
    override fun close() {
        stopped = true
        embedder?.close()
        embedder = null
    }
}
