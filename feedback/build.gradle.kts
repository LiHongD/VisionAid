import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// 反馈层：纯 Kotlin/JVM，定义统一输出契约、非阻塞播报队列与触觉策略，不依赖 Android
plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    testImplementation(libs.junit)
}