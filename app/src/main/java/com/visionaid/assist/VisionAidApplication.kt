package com.visionaid.assist

import android.app.Application
import com.visionaid.assist.di.AppContainer

/**
 * 应用入口：持有全局单例 [AppContainer]（TTS、震动、感知源、协调器均在容器内组装）。
 */
class VisionAidApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}