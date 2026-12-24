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
        // 阿里云公共仓库：补 jcenter 下架的老库（AUSBC 依赖的 immersionbar 3.0.0 只在 jcenter）
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        // AUSBC (UVC 相机引擎) 只发布在 JitPack
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "OnStepGuider"
include(":app")
include(":simulator")
