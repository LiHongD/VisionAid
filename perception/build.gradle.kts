import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// 感知层：仅包含契约（纯 Kotlin/JVM），不依赖 Android，可被眼镜端工程直接复用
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