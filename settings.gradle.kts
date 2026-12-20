pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "VisionAid"

// 三层解耦架构：perception → decision → feedback 为纯 Kotlin/JVM 模块（不依赖 Android），
// 未来眼镜端可直接复用这三个模块；:app 仅承载手机端专属实现（相机、TTS、震动、UI）。
include(":perception", ":decision", ":feedback", ":app")