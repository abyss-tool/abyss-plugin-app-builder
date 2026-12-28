import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.abyss.plugin.appbuilder"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.abyss.plugin.appbuilder"
        minSdk = 26
        // targetSdk 钉 28：组织统一红线（主壳 ADR-003 同款决策）——
        // 执行域的 W^X 依赖已由 abyss-plugin-linux 仓承载；升 target 属
        // breaking，另册评估。
        targetSdk = 28
        // 版本单一事实源 = 仓库根 plugin.json "version"（CI 门禁校验一致）；
        // 构建期由 gradle 从 plugin.json 读取，避免第三处手写漂移。
        val manifestJson = runCatching { file("../plugin.json").readText() }.getOrDefault("{}")
        val version = Regex("\"version\"\\s*:\\s*\"([^\"]+)\"")
            .find(manifestJson)?.groupValues?.getOrNull(1) ?: "0.1.0"
        versionName = version
        versionCode = 5
    }

    signingConfigs {
        create("release") {
            // N-APP-001 FR-004：独立 keystore 经 secrets 注入（与宿主签名
            // 分离；宿主安装走 SHA-256 + 发布者白名单校验）。材料缺失时
            // 降级为 unsigned 产物 —— 编译门禁照常，发布由 Release 门禁兜底。
            val storeFile = System.getenv("ABYSS_PLUGIN_KEYSTORE_FILE")
            if (storeFile != null) {
                this.storeFile = file(storeFile)
                // keystore 为 PKCS12(python cryptography 产,30 年自签)
                storeType = "PKCS12"
                storePassword = System.getenv("ABYSS_PLUGIN_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ABYSS_PLUGIN_KEY_ALIAS")
                keyPassword = System.getenv("ABYSS_PLUGIN_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (System.getenv("ABYSS_PLUGIN_KEYSTORE_FILE") != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures {
        // Material 3 界面（Jetpack Compose；接线方式同 abyss-plugin-linux）
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint {
        disable += "ExpiredTargetSdkVersion"
    }
}

// Kotlin 2.3 起 jvmTarget 必须走 compilerOptions DSL（kotlinOptions 已禁用）
kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // ── 瘦客户端模块（ARC-103 §5）──────────────────────────────
    implementation(project(":runtime-client"))
    implementation(project(":runtime-android"))
    implementation(project(":precheck"))
    // Material 3 工程模板（纯文本生成）
    implementation(project(":templates"))
    // 本地流水线（DAG 步骤 + 内容缓存 + 内置模板）
    implementation(project(":pipeline"))

    // Material 3 界面（Compose BOM 与主仓同线）。契约仍以镜像副本内置
    //（唯一事实源 = 主仓 plugin-sdk，AIDL 桥工件发布后改经发布工件）。
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    // 图标：material3 1.4 起不再传递依赖 material-icons-core，需要显式声明（版本由 BOM 管理）
    implementation("androidx.compose.material:material-icons-core")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation(libs.activity.compose)
    implementation(libs.androidx.core.ktx)

    testImplementation(kotlin("test"))
}
