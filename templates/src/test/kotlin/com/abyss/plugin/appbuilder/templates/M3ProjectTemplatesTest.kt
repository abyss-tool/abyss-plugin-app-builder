package com.abyss.plugin.appbuilder.templates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 模板生成：文件集合完整、占位符全部替换、包名与应用名净化。 */
class M3ProjectTemplatesTest {

    private val expectedRootFiles = setOf(
        "settings.gradle.kts", "build.gradle.kts", "gradle.properties", "app/build.gradle.kts",
        "app/proguard-rules.pro", ".gitignore", "app/src/main/AndroidManifest.xml",
        "app/src/main/res/values/strings.xml", "app/src/main/res/values/themes.xml",
        "app/src/main/kotlin/com/example/demo/MainActivity.kt",
        "app/src/main/kotlin/com/example/demo/ui/theme/Theme.kt",
        "app/src/main/kotlin/com/example/demo/ui/theme/Color.kt",
        "app/src/main/kotlin/com/example/demo/ui/theme/Type.kt",
    )

    @Test
    fun `每个模板都生成完整工程且占位符全部替换`() {
        M3Template.entries.forEach { template ->
            val files = M3ProjectTemplates.files(template, "演示\"应用<1>", "com.example.demo")
            assertEquals(template.id, expectedRootFiles, files.keys)
            files.forEach { (path, content) ->
                assertFalse("$template.id 的 $path 仍含占位符：${content.substringAfter("{{").take(20)}", content.contains("{{"))
                assertTrue("$template.id 的 $path 为空", content.isNotBlank())
            }
            assertTrue(files.getValue("settings.gradle.kts").contains("""rootProject.name = "演示应用1""""))
            assertTrue(files.getValue("app/build.gradle.kts").contains("applicationId = \"com.example.demo\""))
            assertEquals(1, Regex("androidx.compose.material3:material3").findAll(files.getValue("app/build.gradle.kts")).count())
        }
    }

    @Test
    fun `WebView 模板声明联网权限而其余模板不声明`() {
        assertTrue(M3ProjectTemplates.files(M3Template.WEBVIEW, "W", "com.example.w").getValue("app/src/main/AndroidManifest.xml").contains("android.permission.INTERNET"))
        assertFalse(M3ProjectTemplates.files(M3Template.EMPTY, "E", "com.example.e").getValue("app/src/main/AndroidManifest.xml").contains("android.permission.INTERNET"))
    }

    @Test
    fun `包名与应用名净化`() {
        assertTrue(M3ProjectTemplates.isPackageNameValid("com.example.app"))
        assertFalse(M3ProjectTemplates.isPackageNameValid("app"))
        assertFalse(M3ProjectTemplates.isPackageNameValid("com.1bad"))
        assertEquals("com.example.app", M3ProjectTemplates.sanitizePackageName("Bad Name"))
        assertEquals("My App", M3ProjectTemplates.sanitizeAppName("   "))
        assertEquals("ab", M3ProjectTemplates.sanitizeAppName("a<b"))
    }

    @Test
    fun `SDK 档位与工具链版本写入生成工程`() {
        val build = M3ProjectTemplates.files(M3Template.EMPTY, "E", "com.example.e").getValue("app/build.gradle.kts")
        assertTrue(build.contains("compileSdk = ${M3ProjectTemplates.COMPILE_SDK}"))
        assertTrue(build.contains("minSdk = ${M3ProjectTemplates.MIN_SDK}"))
        assertTrue(build.contains("targetSdk = ${M3ProjectTemplates.TARGET_SDK}"))
        // AGP 版本写在根构建脚本（apply false），app 模块只声明插件 id。
        assertTrue(M3ProjectTemplates.files(M3Template.EMPTY, "E", "com.example.e").getValue("build.gradle.kts").contains(M3ProjectTemplates.AGP_VERSION))
        assertTrue(build.contains(M3ProjectTemplates.COMPOSE_BOM))
    }

    /**
     * CI 的 m3-template-smoke 作业把模板落盘后真实构建一次：
     * 设置环境变量 M3_TEMPLATE_EXPORT=<目录> 时导出全部模板，平时不产生任何副作用。
     */
    @Test
    fun `按环境变量导出模板供 CI 真实构建`() {
        val target = System.getenv("M3_TEMPLATE_EXPORT") ?: return
        M3Template.entries.forEach { template ->
            val dir = File(target, template.id)
            M3ProjectTemplates.files(template, "M3 Smoke", "com.example.smoke").forEach { (path, content) ->
                val file = File(dir, path)
                file.parentFile?.mkdirs()
                file.writeText(content)
            }
        }
    }
}
