package com.abyss.plugin.appbuilder.precheck

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 项目自动识别：文件形态 + 清单文本 → 类型 / 名称 / 包名 / 推荐路径 / 所需环境。 */
class ProjectDetectorTest {

    @Test
    fun `识别单模块 Android Compose 工程`() {
        val profile = ProjectDetector.detect(
            ProjectInput(
                files = listOf(
                    "settings.gradle.kts", "build.gradle.kts", "gradle.properties",
                    "app/build.gradle.kts", "app/src/main/AndroidManifest.xml",
                    "app/src/main/kotlin/com/example/demo/MainActivity.kt",
                ),
                contents = mapOf(
                    "settings.gradle.kts" to "pluginManagement {}\nrootProject.name = \"Demo App\"\ninclude(\":app\")\n",
                    "app/build.gradle.kts" to "plugins { id(\"com.android.application\") }\nandroid { namespace = \"com.example.demo\" }\n" +
                        "dependencies { implementation(platform(androidx.compose:compose-bom)) }",
                    "app/src/main/AndroidManifest.xml" to "<manifest package=\"com.example.demo\"/>",
                ),
            ),
        )
        assertEquals(ProjectType.ANDROID_GRADLE, profile.type)
        assertEquals("Demo App", profile.appName)
        assertEquals("com.example.demo", profile.packageName)
        assertEquals("com.example.demo", profile.applicationId)
        assertTrue(profile.usesCompose)
        assertEquals(setOf("Kotlin"), profile.languages)
        assertEquals(listOf("app"), profile.modules)
        assertEquals(ProjectShape.Path.GRADLE, profile.recommendedPath)
        assertEquals(ProjectDetector.ANDROID_PACKAGES, profile.requiredPackages)
    }

    @Test
    fun `识别多模块工程并给出耗时提示`() {
        val profile = ProjectDetector.detect(
            ProjectInput(
                files = listOf("settings.gradle.kts", "app/build.gradle", "feature/home/build.gradle", "app/src/main/AndroidManifest.xml"),
                contents = mapOf(
                    "settings.gradle.kts" to "include(\":app\", \":feature:home\")\n",
                    "app/build.gradle" to "plugins { id 'com.android.application' }\n",
                ),
            ),
        )
        assertEquals(ProjectType.ANDROID_GRADLE_MULTI, profile.type)
        assertEquals(listOf("app", "feature:home"), profile.modules)
        assertTrue(profile.notes.any { it.contains("15–30 分钟") })
    }

    @Test
    fun `识别纯 Java 工程与网页与 Python 工程`() {
        val java = ProjectDetector.detect(
            ProjectInput(files = listOf("settings.gradle", "build.gradle", "src/main/java/Main.java"), contents = mapOf("build.gradle" to "plugins { java }")),
        )
        assertEquals(ProjectType.JAVA_GRADLE, java.type)
        assertEquals(setOf("Java"), java.languages)
        assertEquals(ProjectDetector.JVM_PACKAGES, java.requiredPackages)

        val web = ProjectDetector.detect(ProjectInput(files = listOf("index.html", "style.css")))
        assertEquals(ProjectType.WEB_HTML, web.type)
        assertEquals(ProjectShape.Path.AAPT2_SHELL, web.recommendedPath)
        assertEquals("项目", web.appName)

        val python = ProjectDetector.detect(ProjectInput(files = listOf("main.py", "requirements.txt")))
        assertEquals(ProjectType.PYTHON, python.type)
        assertEquals(ProjectShape.Path.ANPYRA, python.recommendedPath)
        assertEquals(ProjectDetector.PYTHON_PACKAGES, python.requiredPackages)
    }

    @Test
    fun `识别 Flutter 与 React Native 与 Node 工程`() {
        val flutter = ProjectDetector.detect(ProjectInput(files = listOf("pubspec.yaml", "lib/main.dart"), contents = mapOf("pubspec.yaml" to "name: demo\ndependencies:\n  flutter:\n    sdk: flutter\n")))
        assertEquals(ProjectType.FLUTTER, flutter.type)

        val rn = ProjectDetector.detect(ProjectInput(files = listOf("package.json", "App.tsx"), contents = mapOf("package.json" to "{\"name\":\"rnapp\",\"dependencies\":{\"react-native\":\"0.76\"}}")))
        assertEquals(ProjectType.REACT_NATIVE, rn.type)
        assertEquals("rnapp", rn.appName)

        val node = ProjectDetector.detect(ProjectInput(files = listOf("package.json", "server.js"), contents = mapOf("package.json" to "{\"name\":\"api\"}")))
        assertEquals(ProjectType.NODE, node.type)
    }

    @Test
    fun `空目录与未识别目录`() {
        val empty = ProjectDetector.detect(ProjectInput(files = emptyList()))
        assertEquals(ProjectType.EMPTY, empty.type)
        assertTrue(empty.notes.any { it.contains("Material 3") })
        assertNull(empty.packageName)
        assertFalse(empty.usesCompose)

        val unknown = ProjectDetector.detect(ProjectInput(files = listOf("notes.txt", "image.png")))
        assertEquals(ProjectType.UNKNOWN, unknown.type)
    }
}
