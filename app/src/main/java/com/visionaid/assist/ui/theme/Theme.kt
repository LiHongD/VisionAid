package com.visionaid.assist.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** 高对比度深色配色：黑底 + 荧光黄绿主色 + 青色辅助，适配弱视用户与强光 / 暗光演示环境 */
private val HighContrastColors = darkColorScheme(
    primary = Color(0xFFCCFF00),
    onPrimary = Color(0xFF000000),
    primaryContainer = Color(0xFF2A3300),
    onPrimaryContainer = Color(0xFFEEFFAA),
    secondary = Color(0xFF00E5FF),
    onSecondary = Color(0xFF000000),
    secondaryContainer = Color(0xFF00363D),
    onSecondaryContainer = Color(0xFFB8F4FF),
    background = Color(0xFF050505),
    onBackground = Color(0xFFFFFFFF),
    surface = Color(0xFF101010),
    onSurface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFF1C1C1C),
    onSurfaceVariant = Color(0xFFE0E0E0),
    error = Color(0xFFFF3B30),
    onError = Color(0xFFFFFFFF),
    outline = Color(0xFF8A8A8A),
)

@Composable
fun VisionAidTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = HighContrastColors,
        typography = Typography(),
        content = content,
    )
}