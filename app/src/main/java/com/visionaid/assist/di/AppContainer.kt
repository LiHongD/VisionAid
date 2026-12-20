package com.visionaid.assist.di

import android.app.Application
import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import com.visionaid.assist.assist.AssistCoordinator
import com.visionaid.assist.phone.emergency.EmergencyMessenger
import com.visionaid.assist.phone.feedback.AndroidHapticSink
import com.visionaid.assist.phone.feedback.AndroidTtsSink
import com.visionaid.assist.phone.location.LocationProvider
import com.visionaid.assist.phone.perception.CameraXPerceptionSource
import com.visionaid.assist.phone.perception.TfliteObstacleDetector
import com.visionaid.assist.settings.SettingsRepository
import com.visionaid.feedback.AnnouncementQueue
import com.visionaid.perception.PerceptionSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * 手动依赖注入容器（无第三方 DI 框架，离线可编译）：
 * 手机端专属实现（TTS / 震动 / 定位 / 短信分发 / CameraX 源）在此组装，
 * 三层纯 Kotlin 模块（perception / decision / feedback）保持零 Android 依赖。
 */
class AppContainer(private val app: Application) {

    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val settingsRepository = SettingsRepository(app)
    private val ttsSink = AndroidTtsSink(app)
    private val hapticSink = AndroidHapticSink(app)
    private val locationProvider = LocationProvider(app)
    private val emergencyMessenger = EmergencyMessenger(app, locationProvider)

    /** 非阻塞播报队列：AndroidTtsSink 作为 SpeechSink（未来眼镜端可换成骨传导 / 空间音频 Sink） */
    private val announcementQueue = AnnouncementQueue(
        sink = ttsSink,
        clockMs = { System.currentTimeMillis() },
    )

    /**
     * 【手机端专属实现】端侧检测器：懒加载 —— 首次启动相机感知源时加载 assets 中的 TFLite 模型；
     * 模型缺失时 detector.info.isReady=false，实景检测自动降级为“仅画质检测”（仍会播报遮挡/弱光降级提示）。
     */
    private val obstacleDetector: TfliteObstacleDetector by lazy { TfliteObstacleDetector(app) }

    /**
     * 实景摄像头感知源工厂：CameraX 实时帧 + TFLite 推理。
     * 未来眼镜端适配点：把这里替换为眼镜端 PerceptionSource（双目 / ToF）工厂即可，
     * 下游的 AssistCoordinator / DecisionEngine / AnnouncementQueue 完全不用改。
     */
    private val cameraSourceFactory: (LifecycleOwner, PreviewView?) -> PerceptionSource = { owner, preview ->
        CameraXPerceptionSource(
            context = app,
            lifecycleOwner = owner,
            previewView = preview,
            detectorProvider = { obstacleDetector },
        )
    }

    val coordinator: AssistCoordinator by lazy {
        AssistCoordinator(
            context = app,
            scope = scope,
            settingsRepo = settingsRepository,
            tts = ttsSink,
            queue = announcementQueue,
            haptics = hapticSink,
            messenger = emergencyMessenger,
            cameraSourceFactory = cameraSourceFactory,
            personalDetectorProvider = { obstacleDetector },
        )
    }
}
