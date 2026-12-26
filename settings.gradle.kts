// 仓库源顺序：默认先走阿里云国内镜像（本机在国内，构建快几倍）。
// GitHub Actions 的 runner 在美国，maven.aliyun.com 从那边会 502
// （12-26 发 v0.0.2 首次就挂在这：`Received status code 502 from server: Bad Gateway`），
// 所以给 CI 一个开关：环境变量 `FUGUANG_CN_MIRRORS=false` 直接走 google()/mavenCentral()。
// 必须是环境变量 + 就地判断：`pluginManagement {}` 是 settings 脚本里最先求值的块，
// 脚本体里声明的 val / fun 在里面都取不到（实测 `Unresolved reference`），-P 属性也取不到。
pluginManagement {
    repositories {
        if ((System.getenv("FUGUANG_CN_MIRRORS") ?: "true").toBoolean()) {
            maven("https://maven.aliyun.com/repository/google")
            maven("https://maven.aliyun.com/repository/public")
            maven("https://maven.aliyun.com/repository/gradle-plugin")
        }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        if ((System.getenv("FUGUANG_CN_MIRRORS") ?: "true").toBoolean()) {
            maven("https://maven.aliyun.com/repository/google")
            maven("https://maven.aliyun.com/repository/public")
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "fanqie-media"
include(":app")
