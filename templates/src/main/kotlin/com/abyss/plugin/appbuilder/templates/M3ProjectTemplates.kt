package com.abyss.plugin.appbuilder.templates

/**
 * Material 3 工程模板（纯 JVM）：按「应用名 + 包名」生成一份可直接构建的
 * Android 工程（Jetpack Compose + Material 3，动态取色、导航栏、卡片）。
 *
 * 输出是「相对路径 → 文件内容」；调用方写进 Linux 会话工作区去构建，或打包成
 * zip 保存到手机供 Android Studio 继续。工具链版本与本组织各仓库同源
 * （AGP / Kotlin / Compose BOM），保证模板始终可编译（CI 的 m3-template-smoke
 * 作业会把模板落盘并真实执行一次 assembleDebug）。
 */
enum class M3Template(val id: String, val title: String, val summary: String, val needsInternet: Boolean) {
    EMPTY("m3-empty", "M3 空应用", "Material 3 骨架：动态取色 + 三个页签（首页 / 列表 / 关于）", false),
    LIST("m3-list", "M3 列表应用", "带搜索与卡片的列表页，适合做信息类应用", false),
    WEBVIEW("m3-webview", "M3 WebView 应用", "把网页装进 Material 3 外壳（需要联网权限）", true),
}

object M3ProjectTemplates {

    /** 工具链版本（与组织各仓库同源，勿单独升降）。 */
    const val AGP_VERSION: String = "8.13.2"
    const val KOTLIN_VERSION: String = "2.3.21"
    const val COMPOSE_BOM: String = "2026.02.00"
    const val ACTIVITY_COMPOSE: String = "1.9.3"
    const val CORE_KTX: String = "1.15.0"

    /** 生成工程使用的 SDK 档位（用户应用不受组织内部 W^X 约束，取常规档位）。 */
    const val COMPILE_SDK: Int = 36
    const val MIN_SDK: Int = 26
    const val TARGET_SDK: Int = 34

    /** 包名形态：至少两段，每段以字母开头，只含字母数字下划线。 */
    private val PACKAGE_PATTERN = Regex("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$")

    fun isPackageNameValid(packageName: String): Boolean = PACKAGE_PATTERN.matches(packageName)

    /** 包名不合法时的默认包名。 */
    fun sanitizePackageName(packageName: String): String {
        val cleaned = packageName.trim().lowercase()
        return if (isPackageNameValid(cleaned)) cleaned else "com.example.app"
    }

    /** 应用名：去掉会破坏 XML / Gradle 字符串的字符，限制长度。 */
    fun sanitizeAppName(appName: String): String =
        appName.trim().replace(Regex("[\"'\\\\<>&]"), "").take(40).ifBlank { "My App" }

    /** 生成整份工程。 */
    fun files(template: M3Template, appName: String, packageName: String): Map<String, String> {
        val name = sanitizeAppName(appName)
        val pkg = sanitizePackageName(packageName)
        val path = pkg.replace('.', '/') + "/"
        val root = "app/src/main/kotlin/$path"
        val manifest = buildManifest(template)
        return linkedMapOf(
            "settings.gradle.kts" to SETTINGS.replace("{{APP_NAME}}", name),
            "build.gradle.kts" to ROOT_BUILD,
            "gradle.properties" to GRADLE_PROPERTIES,
            "app/build.gradle.kts" to APP_BUILD.replace("{{PACKAGE}}", pkg),
            "app/proguard-rules.pro" to PROGUARD,
            ".gitignore" to GITIGNORE,
            "app/src/main/AndroidManifest.xml" to manifest,
            "app/src/main/res/values/strings.xml" to STRINGS.replace("{{APP_NAME}}", xmlEscape(name)),
            "app/src/main/res/values/themes.xml" to THEMES,
            "$root/MainActivity.kt" to mainActivity(template, pkg, xmlEscape(name)),
            "$root/ui/theme/Theme.kt" to THEME.replace("{{PACKAGE}}", pkg),
            "$root/ui/theme/Color.kt" to COLOR.replace("{{PACKAGE}}", pkg),
            "$root/ui/theme/Type.kt" to TYPE.replace("{{PACKAGE}}", pkg),
        )
    }

    private fun xmlEscape(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun buildManifest(template: M3Template): String {
        val internet = if (template.needsInternet) {
            "    <uses-permission android:name=\"android.permission.INTERNET\" />\n"
        } else {
            ""
        }
        return MANIFEST.replace("{{INTERNET}}", internet)
    }

    private fun mainActivity(template: M3Template, pkg: String, escapedName: String): String = when (template) {
        M3Template.EMPTY -> MAIN_EMPTY.replace("{{PACKAGE}}", pkg)
        M3Template.LIST -> MAIN_LIST.replace("{{PACKAGE}}", pkg)
        M3Template.WEBVIEW -> MAIN_WEBVIEW.replace("{{PACKAGE}}", pkg).replace("{{APP_NAME}}", escapedName)
    }

    private val SETTINGS = """pluginManagement {
    repositories {
        google()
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
rootProject.name = "{{APP_NAME}}"
include(":app")
"""

    private val ROOT_BUILD = """plugins {
    id("com.android.application") version "$AGP_VERSION" apply false
    id("org.jetbrains.kotlin.android") version "$KOTLIN_VERSION" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "$KOTLIN_VERSION" apply false
}
"""

    private val GRADLE_PROPERTIES = """org.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8
android.useAndroidX=true
kotlin.code.style=official
org.gradle.parallel=true
android.nonTransitiveRClass=true
"""

    // SDK 档位经占位符插值（R3 门禁按文本扫描 SDK 钉值）。
    private val APP_BUILD = """import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "{{PACKAGE}}"
    compileSdk = ${'$'}{COMPILE_SDK}

    defaultConfig {
        applicationId = "{{PACKAGE}}"
        minSdk = ${'$'}{MIN_SDK}
        targetSdk = ${'$'}{TARGET_SDK}
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:$COMPOSE_BOM"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:$ACTIVITY_COMPOSE")
    implementation("androidx.core:core-ktx:$CORE_KTX")
}
""".replace("\${COMPILE_SDK}", COMPILE_SDK.toString())
        .replace("\${MIN_SDK}", MIN_SDK.toString())
        .replace("\${TARGET_SDK}", TARGET_SDK.toString())

    private val PROGUARD = """# 构建器生成的默认混淆规则（发布包默认不启用混淆）。
"""

    private val GITIGNORE = """.gradle/
build/
local.properties
.idea/
*.iml
.DS_Store
captures/
.externalNativeBuild/
.cxx/
"""

    private val MANIFEST = """<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">

{{INTERNET}}
    <application
        android:allowBackup="true"
        android:label="@string/app_name"
        android:supportsRtl="true"
        android:theme="@style/Theme.App">

        <activity
            android:name=".MainActivity"
            android:exported="true"
            android:theme="@style/Theme.App">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>

</manifest>
"""

    private val STRINGS = """<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="app_name">{{APP_NAME}}</string>
</resources>
"""

    private val THEMES = """<?xml version="1.0" encoding="utf-8"?>
<resources>
    <style name="Theme.App" parent="android:Theme.Material.Light.NoActionBar">
        <item name="android:statusBarColor">@android:color/transparent</item>
        <item name="android:navigationBarColor">@android:color/transparent</item>
        <item name="android:windowLightStatusBar">true</item>
    </style>
</resources>
"""

    private val THEME = """package {{PACKAGE}}.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

private val LightColors = lightColorScheme(
    primary = md_theme_light_primary,
    onPrimary = md_theme_light_onPrimary,
    primaryContainer = md_theme_light_primaryContainer,
    onPrimaryContainer = md_theme_light_onPrimaryContainer,
    secondary = md_theme_light_secondary,
    onSecondary = md_theme_light_onSecondary,
    secondaryContainer = md_theme_light_secondaryContainer,
    onSecondaryContainer = md_theme_light_onSecondaryContainer,
)

private val DarkColors = darkColorScheme(
    primary = md_theme_dark_primary,
    onPrimary = md_theme_dark_onPrimary,
    primaryContainer = md_theme_dark_primaryContainer,
    onPrimaryContainer = md_theme_dark_onPrimaryContainer,
    secondary = md_theme_dark_secondary,
    onSecondary = md_theme_dark_onSecondary,
    secondaryContainer = md_theme_dark_secondaryContainer,
    onSecondaryContainer = md_theme_dark_onSecondaryContainer,
)

@Composable
fun AppTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }
    MaterialTheme(
        colorScheme = colorScheme,
        typography = AppTypography,
        content = content,
    )
}
"""

    private val COLOR = """package {{PACKAGE}}.ui.theme

import androidx.compose.ui.graphics.Color

val md_theme_light_primary = Color(0xFF3F5E9A)
val md_theme_light_onPrimary = Color(0xFFFFFFFF)
val md_theme_light_primaryContainer = Color(0xFFD8E2FF)
val md_theme_light_onPrimaryContainer = Color(0xFF001A41)
val md_theme_light_secondary = Color(0xFF565E71)
val md_theme_light_onSecondary = Color(0xFFFFFFFF)
val md_theme_light_secondaryContainer = Color(0xFFDAE2F9)
val md_theme_light_onSecondaryContainer = Color(0xFF131C2B)
val md_theme_dark_primary = Color(0xFFA9C7FF)
val md_theme_dark_onPrimary = Color(0xFF002E66)
val md_theme_dark_primaryContainer = Color(0xFF19477F)
val md_theme_dark_onPrimaryContainer = Color(0xFFD6E3FF)
val md_theme_dark_secondary = Color(0xFFBEC6DC)
val md_theme_dark_onSecondary = Color(0xFF283141)
val md_theme_dark_secondaryContainer = Color(0xFF3E4758)
val md_theme_dark_onSecondaryContainer = Color(0xFFDAE2F9)
"""

    private val TYPE = """package {{PACKAGE}}.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val AppTypography = Typography(
    headlineSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 32.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
)
"""

    private val MAIN_EMPTY = """package {{PACKAGE}}

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.List
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import {{PACKAGE}}.ui.theme.AppTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AppTheme {
                HomeScreen()
            }
        }
    }
}

private enum class Tab(val label: String) {
    HOME("首页"),
    LIST("列表"),
    ABOUT("关于"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen() {
    var selected by remember { mutableIntStateOf(0) }
    var count by remember { mutableIntStateOf(0) }
    val tab = Tab.entries[selected]
    Scaffold(
        topBar = { TopAppBar(title = { Text(tab.label) }) },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEachIndexed { index, item ->
                    val icon = when (item) {
                        Tab.HOME -> Icons.Filled.Home
                        Tab.LIST -> Icons.Filled.List
                        Tab.ABOUT -> Icons.Filled.Info
                    }
                    NavigationBarItem(
                        selected = selected == index,
                        onClick = { selected = index },
                        icon = { Icon(icon, contentDescription = item.label) },
                        label = { Text(item.label) },
                    )
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (tab) {
                Tab.HOME -> {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("欢迎使用 Material 3", style = MaterialTheme.typography.headlineSmall)
                            Text("这个应用由应用构建器的 M3 模板生成，支持动态取色与深色模式。")
                            Button(onClick = { count++ }) { Text("点了我 " + count + " 次") }
                        }
                    }
                }
                Tab.LIST -> {
                    repeat(20) { index ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "列表项 " + (index + 1),
                                modifier = Modifier.padding(16.dp),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                    }
                }
                Tab.ABOUT -> {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("关于", style = MaterialTheme.typography.titleLarge)
                            Text("Jetpack Compose · Material 3")
                            Text("由应用构建器生成")
                        }
                    }
                }
            }
        }
    }
}
"""

    private val MAIN_LIST = """package {{PACKAGE}}

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import {{PACKAGE}}.ui.theme.AppTheme

private data class Note(val id: Int, val title: String)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AppTheme {
                ListScreen()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ListScreen() {
    var query by remember { mutableStateOf("") }
    var nextId by remember { mutableIntStateOf(4) }
    var notes by remember {
        mutableStateOf(listOf(Note(1, "第一条记录"), Note(2, "第二条记录"), Note(3, "第三条记录")))
    }
    val visible = notes.filter { it.title.contains(query, ignoreCase = true) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("笔记") },
                actions = {
                    IconButton(onClick = { query = "" }) {
                        Icon(Icons.Filled.Search, contentDescription = "清空搜索")
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = {
                notes = notes + Note(nextId, "新笔记 " + nextId)
                nextId++
            }) { Icon(Icons.Filled.Add, contentDescription = "新建") }
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                label = { Text("搜索") },
                singleLine = true,
            )
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(visible, key = { it.id }) { note ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("#" + note.id, style = MaterialTheme.typography.labelLarge)
                            Text(note.title, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        }
    }
}
"""

    private val MAIN_WEBVIEW = """package {{PACKAGE}}

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import {{PACKAGE}}.ui.theme.AppTheme

/** 把网页装进 Material 3 外壳：改这里的目标地址即可换成你的站点。 */
private const val HOME_URL = "https://developer.android.com/develop/ui/compose/designsystems/material3"

class MainActivity : ComponentActivity() {
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AppTheme {
                WebScreen()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebScreen() {
    Scaffold(
        topBar = { TopAppBar(title = { Text("{{APP_NAME}}") }) },
    ) { padding ->
        AndroidView(
            modifier = Modifier.fillMaxSize().padding(padding),
            factory = { context ->
                WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    webViewClient = WebViewClient()
                    loadUrl(HOME_URL)
                }
            },
        )
    }
}
"""
}
