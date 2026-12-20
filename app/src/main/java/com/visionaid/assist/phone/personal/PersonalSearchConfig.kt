package com.visionaid.assist.phone.personal

import com.visionaid.feedback.SonarSettings

internal object PersonalSearchConfig {
    const val MODEL_ASSET = "models/personal_embedder.tflite"
    const val MODEL_SIZE = 224
    const val THREADS = 4
    const val ENROLL_MS = 5800L
    const val CAMERA_START_TIMEOUT_MS = 7000L
    const val SAMPLE_INTERVAL_MS = 300L
    const val MIN_TEMPLATES = 8
    const val MAX_TEMPLATES = 12
    const val ENROLL_DUPLICATE = .94f
    const val MAX_ENROLL_BOX_AREA = .75f
    const val MAX_SEARCH_BOX_AREA = .85f
    const val CROP_MARGIN = .10f
    const val CENTER_ENROLL = .50f
    const val CENTER_SEARCH = .45f
    const val SIDE_OFFSET = .25f
    const val PROPOSAL_CONFIDENCE = .20f
    const val MAX_DETECTOR_CANDIDATES = 6
    const val PROPOSAL_SCAN_LIMIT = 48
    const val PROPOSAL_NMS_IOU = .50f
    const val NORMAL_BUDGET = 7
    const val REDUCED_BUDGET = 3
    const val LATENCY_WINDOW = 5
    const val LATENCY_LIMIT_MS = 140f
    const val LATENCY_RECOVERY_MS = 105f
    const val MATCH_THRESHOLD = .72f
    const val LOCK_FRAMES = 2
    const val KEEP_FRAMES = 1
    const val LOCK_IOU = .30f
    const val CLOSE_IMAGE_AREA = .18f
    const val CENTER_TOLERANCE = .12f
    const val HAND_TOLERANCE = .10f
    const val HAND_CONFIDENCE = .45f
    const val MAX_ROTATION_RATE = .95f
    const val MAX_PITCH_DEGREES = 52f
    const val POSE_MAX_AGE_MS = 500L
    const val MAX_FRAME_AGE_MS = 700L
    const val PROMPT_INTERVAL_MS = 2800L
    const val THUMB_SIZE = 96
    const val MAX_NAME_LENGTH = 64
    const val THUMB_MAX_BYTES = 48 * 1024
    const val MAX_LIBRARY_ITEMS = 60
    val SONAR = SonarSettings(3000L, 260f, 420f, 1150f, 1050L, 240L, CLOSE_IMAGE_AREA)
}
