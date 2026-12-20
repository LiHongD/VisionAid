import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.visionaid.assist"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.visionaid.assist"
        minSdk = 26
        targetSdk = 34
        versionCode = 7
        versionName = "0.3.6"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // 端侧模型以未压缩形式打包，避免运行时解压拷贝，降低加载延迟
    androidResources {
        noCompress += "tflite"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

val offlineModelAssets = layout.projectDirectory.dir("src/main/assets/models")
val verifyOfflineModelAssets by tasks.registering {
    val model = offlineModelAssets.file("efficientdet_lite0.tflite")
    val labels = offlineModelAssets.file("efficientdet_labels.tsv")
    inputs.files(model, labels)
    doLast {
        check(model.asFile.isFile && model.asFile.length() > 8 && labels.asFile.isFile && labels.asFile.length() > 0) {
            "内置识别模型或标签缺失，请恢复 app/src/main/assets/models 中的 EfficientDet-Lite0 资产。"
        }
        val header = model.asFile.inputStream().use { it.readNBytes(8) }
        check(header.copyOfRange(4, 8).decodeToString() == "TFL3") { "内置识别模型的 TFLite 文件头无效。" }
    }
}

tasks.named("preBuild") {
    dependsOn(verifyOfflineModelAssets)
}

dependencies {
    // 三层纯 Kotlin 模块（眼镜端可原样复用）
    implementation(project(":perception"))
    implementation(project(":decision"))
    implementation(project(":feedback"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.datastore.preferences)

    // Compose UI
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)

    // 手机端专属实现：CameraX 实时帧 + TensorFlow Lite 端侧推理
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.tensorflow.lite)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
