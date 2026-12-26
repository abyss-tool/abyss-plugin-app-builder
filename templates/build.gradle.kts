import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
}

// :templates —— Material 3 工程模板（纯文本生成，零 Android 依赖）。
// 生成的工程由 CI 的 m3-template-smoke 作业落盘后真实构建一次，保证模板可编译。
kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
