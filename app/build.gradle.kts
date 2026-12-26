// 正式签名（2026-12-26 老板拍板）：四个环境变量齐全才走 release 签名，缺任何一个退回 debug 并打警告。
// CI 从 GitHub Secrets 注入；本机从 ~/.config/alma/secrets/ 读（见 docs/发版流程.md「正式签名」）。
// 钥匙丢了 = 老用户再也无法覆盖升级，必须异地备份。
fun envSecret(name: String): String? = System.getenv(name)?.trim()?.ifEmpty { null }

val releaseKeystore = envSecret("FUGUANG_KEYSTORE")
val releaseKeystorePassword = envSecret("FUGUANG_KEYSTORE_PASSWORD")
val releaseKeyAlias = envSecret("FUGUANG_KEY_ALIAS")
val releaseKeyPassword = envSecret("FUGUANG_KEY_PASSWORD")
val releaseSigningReady =
    listOf(releaseKeystore, releaseKeystorePassword, releaseKeyAlias, releaseKeyPassword).all { it != null }

fun Project.buildConfigString(property: String, default: String = ""): String {
    val raw = (findProperty(property) as String?)?.trim()?.ifEmpty { default } ?: default
    return "\"" + raw.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

fun Project.buildConfigBool(property: String, defaultValue: Boolean): Boolean {
    val raw = (findProperty(property) as String?)?.trim()?.lowercase()
    return when (raw) {
        null, "" -> defaultValue
        "true", "1", "on", "yes" -> true
        "false", "0", "off", "no" -> false
        else -> defaultValue
    }
}

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.fanqie.media"
    compileSdk = 34

    // D2-S1 返工 2：TVBox spider 垫片定稿位置 = 独立源目录 app/src/spider-shim/java
    // 挂进 main sourceSet（方案 A）。选型理由：垫片是运行时被真实第三方 jar（DexClassLoader）
    // 反射/强转使用的 com.github.catvod.* 类型，必须与 app 同 classloader、进所有构建变体，
    // 独立 module 只多一层依赖声明而无 classloader 隔离收益（jar 反射按类名解析，不受 module 边界保护）；
    // 隔离需求用目录边界（spider-shim/ 与 main/ 分开）+ 本注释满足，且保留日后整体迁为
    // 独立 module 的最小成本（只改此处 srcDir）。D1 验收返工 1 的"占位桩进构建获得回归保护"由本接线达成。
    sourceSets {
        getByName("main") {
            java.srcDir("src/spider-shim/java")
        }
    }

    defaultConfig {
        applicationId = "com.fanqie.media"
        minSdk = 23
        targetSdk = 34
        versionCode = 2
        versionName = "0.0.2"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Remote source delivery endpoint and signing key.
        // Set fanqieSourcesBaseUrl / fanqieSourcesHmacKey in ~/.gradle/gradle.properties
        // or pass via -P at build time; keep placeholder in public source control.
        buildConfigField(
            "String",
            "SOURCES_BASE_URL",
            project.buildConfigString("fanqieSourcesBaseUrl", "https://api.example.com"),
        )
        buildConfigField(
            "String",
            "SOURCES_HMAC_KEY",
            project.buildConfigString(
                "fanqieSourcesHmacKey",
                "CHANGE_ME_HMAC_KEY",
            ),
        )
        // Upload shared-key header hook; server enforcement lands on the VPS.
        buildConfigField(
            "String",
            "REPORTS_SHARED_KEY",
            project.buildConfigString("fanqieReportsSharedKey"),
        )
        // In-app OTA update config: defaults to ${SOURCES_BASE_URL}/v1/app/update.json;
        // optional fanqieUpdateUrl overrides the server manifest URL, and optional
        // fanqieGithubRepo ("owner/repo") enables GitHub Releases fallback/mirror.
        buildConfigField(
            "String",
            "UPDATE_MANIFEST_URL",
            project.buildConfigString("fanqieUpdateUrl"),
        )
        buildConfigField(
            "String",
            "UPDATE_GITHUB_REPO",
            project.buildConfigString("fanqieGithubRepo", "overqaq/fuguang-media"),
        )
        // Cold-start P1 rollback switch. Release default is on; build with
        // -PfanqieColdStartLazyVod=false to ship the old eager behavior.
        // Debug builds can override at runtime via Settings.Global
        // "fanqie_cold_start_lazy_vod" (see ColdStartConfig).
        buildConfigField(
            "boolean",
            "COLD_START_LAZY_VOD",
            project.buildConfigBool("fanqieColdStartLazyVod", true).toString(),
        )
        // Item 63 rapid-switch rollback switch: the last switch of a <=1.5s
        // rapid-zapping window uses the aggressive 3s rank1 path. Default on;
        // build with -PfanqieRapidSwitchAggressive=false to ship the old 8s
        // behavior. Debug builds can override at runtime via Settings.Global
        // "fanqie_rapid_switch_aggressive" (see ColdStartConfig).
        buildConfigField(
            "boolean",
            "RAPID_SWITCH_AGGRESSIVE",
            project.buildConfigBool("fanqieRapidSwitchAggressive", true).toString(),
        )
    }

    signingConfigs {
        if (releaseSigningReady) {
            create("release") {
                storeFile = file(releaseKeystore!!)
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = if (releaseSigningReady) {
                signingConfigs.getByName("release")
            } else {
                logger.warn(
                    "浮光签名：没配 FUGUANG_KEYSTORE / FUGUANG_KEYSTORE_PASSWORD / " +
                        "FUGUANG_KEY_ALIAS / FUGUANG_KEY_PASSWORD，release 包退回 debug 签名（只能覆盖装 debug 版的设备）",
                )
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
        // Compose Strong Skipping Mode：自动跳过含 List/Map/State 等非稳定参数的无变更组合，
        // 并自动记忆化 lambda，三端（手机/平板/TV）重组开销大幅下降。
        freeCompilerArgs += listOf(
            "-P",
            "plugin:androidx.compose.compiler.plugins.kotlin:strongSkipping=true",
        )
    }

    buildFeatures {
        compose = true
        // Fix2: BuildConfig.DEBUG is the single gate for the STALL test injection.
        // Item 18 already enabled buildConfig for the three source/report fields below.
        buildConfig = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = false
        warningsAsErrors = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.2")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    implementation("androidx.media3:media3-exoplayer:1.3.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.3.1")
    implementation("androidx.media3:media3-ui:1.3.1")
    // music_：后台播放会话（通知栏/锁屏/音频焦点/耳机拔出），规格 §5。
    implementation("androidx.media3:media3-session:1.3.1")
    // music_ §M3：洛雪（LX）音源脚本兼容层——QuickJS 跑脚本，注入 globalThis.lx。
    // 选型理由见 docs/音乐板块规格_20261224.md §5：Rhino 不支持 async/await、
    // WebView 在盒子内存/生命周期不划算、V8 体积大；QuickJS 单 ABI 约 1.3MB。
    implementation("wang.harlon.quickjs:wrapper-android:3.2.3")

    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.6.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlin:kotlin-test:1.9.24")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    testImplementation("org.json:json:20240303")

    // devtest_（设备验收程序化改革·代码段）：instrumentation 端到端套件。
    // 只加测试依赖，不改任何 app 主逻辑；断言 = logcat token 原句 + dump 结构。
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.06.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test:runner:1.5.2")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    androidTestImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
}

tasks.withType<Test>().configureEach {
    testLogging {
        showStandardStreams = true
        events("passed", "failed", "skipped")
    }
}
