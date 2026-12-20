import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// 决策层：纯 Kotlin/JVM，仅依赖感知层契约，不含任何硬件相关代码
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
    api(project(":perception"))
    testImplementation(libs.junit)
}