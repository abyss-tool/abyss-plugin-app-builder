import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// :runtime-android —— 主壳 Linux 能力中介的 Android 绑定层。
//
// 纪律（与 :runtime-client 头注一致）：AIDL 只能在 Android library 模块编译，
// 纯 JVM 契约逻辑（握手引导 / grant 策略 / 状态机）留在 :runtime-client；
// 本模块 src/main/aidl 是主壳 ILinuxRuntimeBroker / ILinuxSession 契约的
// 客户端侧副本（逐字镜像主仓 core/linux-runtime —— 修改须与主壳同步）。
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.parcelize)
}

android {
    namespace = "com.abyss.plugin.appbuilder.runtimeandroid"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        aidl = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    api(project(":runtime-client"))
    testImplementation(libs.junit)
}
