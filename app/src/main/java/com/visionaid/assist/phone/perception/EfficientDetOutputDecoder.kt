package com.visionaid.assist.phone.perception

internal class EfficientDetOutputDecoder(labelTable: List<String>) {
    private val labels = labelTable.map { row ->
        if (row == "???") null else {
            val (name, displayName) = row.split('\t', limit = 2)
            name to displayName
        }
    }

    init {
        require(labels.size == 90 && labels.count { it != null } == 80) { "COCO 标签索引表无效" }
    }

    fun decode(
        boxes: Array<FloatArray>,
        classes: FloatArray,
        scores: FloatArray,
        count: Float,
        transform: LetterboxTransform,
        threshold: Float = RecognitionConfig.CONF_THRESHOLD,
    ): List<RawDetection> {
        if (!count.isFinite()) return emptyList()
        val limit = count.toInt().coerceIn(0, minOf(boxes.size, classes.size, scores.size))
        return buildList {
            for (i in 0 until limit) {
                val score = scores[i]
                if (!score.isFinite() || score < threshold || score > 1f) continue
                val classId = classes[i].toInt()
                if (classes[i] != classId.toFloat()) continue
                val (name, displayName) = labels.getOrNull(classId) ?: continue
                val box = boxes[i]
                if (box.any { !it.isFinite() } || box[2] <= box[0] || box[3] <= box[1]) continue
                add(RawDetection(name, score, transform.toFrameBox(box[0], box[1], box[2], box[3]), displayName))
            }
        }
    }
}
