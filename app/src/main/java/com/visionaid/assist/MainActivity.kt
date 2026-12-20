package com.visionaid.assist

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import com.visionaid.assist.ui.AssistScreen
import com.visionaid.assist.ui.theme.VisionAidTheme

/**
 * 唯一 Activity：全屏（沉浸式）+ 常亮，承载 [AssistScreen] 盲操作画布。
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 盲操作场景下屏幕需要保持常亮
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val coordinator = (application as VisionAidApplication).container.coordinator
        setContent {
            VisionAidTheme {
                AssistScreen(coordinator)
            }
        }
    }
}