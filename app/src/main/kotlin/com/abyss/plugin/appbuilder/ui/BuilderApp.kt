@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.abyss.plugin.appbuilder.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.abyss.plugin.appbuilder.BuilderController
import com.abyss.plugin.appbuilder.PluginContract
import com.abyss.plugin.appbuilder.runtime.BuilderEvent
import com.abyss.plugin.appbuilder.runtime.BuilderState
import com.abyss.plugin.appbuilder.runtime.BuilderTab
import com.abyss.plugin.appbuilder.runtime.RuntimeStatus

/** 宽度达到这个值（dp）时改用侧边导航栏。 */
private const val RAIL_MIN_WIDTH_DP = 600

/**
 * 应用构建器根界面：顶栏 + 五个页签（窄屏底部导航，宽屏侧边导航）+ 消息条。
 * 状态来自进程级的 [BuilderController]，界面只负责渲染与派发事件。
 */
@Composable
fun BuilderApp(onPickProject: () -> Unit, onSaveArtifact: (String) -> Unit, onExportPipeline: () -> Unit) {
    val state = remember { mutableStateOf(BuilderController.state) }
    DisposableEffect(Unit) {
        val listener: (BuilderState) -> Unit = { state.value = it }
        BuilderController.subscribe(listener)
        onDispose { BuilderController.unsubscribe(listener) }
    }
    val current = state.value
    val snackbarHostState = remember { SnackbarHostState() }
    val message = current.message
    LaunchedEffect(message?.id) {
        if (message != null) {
            snackbarHostState.showSnackbar(message.text)
            BuilderController.dispatch(BuilderEvent.MessageConsumed)
        }
    }

    val wide = LocalConfiguration.current.screenWidthDp >= RAIL_MIN_WIDTH_DP
    var menuOpen by remember { mutableStateOf(false) }
    var aboutOpen by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    // 设置从底部弹层进入，底部导航只保留五个目的地（Material 3 导航栏建议上限）。
    val navTabs = BuilderTab.entries.filter { it != BuilderTab.SETTINGS }

    // N-APR-001：唯一主题入口 —— 外观快照经 AppearanceClient（宿主 Provider 下发）。
    com.abyss.plugin.appbuilder.appearance.AbyssAppearanceTheme(
        client = com.abyss.plugin.appbuilder.appearance.AppearanceClientHub.shared,
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("应用构建器", style = MaterialTheme.typography.titleLarge)
                            Text(
                                text = runtimeHeadline(current),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    },
                    actions = {
                        IconButton(onClick = { settingsOpen = true }) {
                            Icon(Icons.Filled.Settings, contentDescription = "设置")
                        }
                        IconButton(onClick = { BuilderController.refreshRuntime() }) {
                            Icon(Icons.Filled.Refresh, contentDescription = "重新检测运行环境")
                        }
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "更多选项")
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("重新检测运行环境") },
                                onClick = {
                                    menuOpen = false
                                    BuilderController.refreshRuntime()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("打开 Linux 运行环境") },
                                onClick = {
                                    menuOpen = false
                                    BuilderController.openRuntime()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("打开主壳") },
                                onClick = {
                                    menuOpen = false
                                    BuilderController.openHost()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("关于应用构建器") },
                                onClick = {
                                    menuOpen = false
                                    aboutOpen = true
                                },
                            )
                        }
                    },
                )
            },
            bottomBar = {
                if (!wide) {
                    NavigationBar {
                        navTabs.forEach { tab ->
                            NavigationBarItem(
                                selected = current.tab == tab,
                                onClick = { BuilderController.dispatch(BuilderEvent.TabSelected(tab)) },
                                icon = { TabIcon(tab, current.unreadErrors) },
                                label = { Text(tab.label) },
                            )
                        }
                    }
                }
            },
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        ) { padding ->
            Row(Modifier.fillMaxSize().padding(padding)) {
                if (wide) {
                    NavigationRail {
                        Spacer(Modifier.height(12.dp))
                        navTabs.forEach { tab ->
                            NavigationRailItem(
                                selected = current.tab == tab,
                                onClick = { BuilderController.dispatch(BuilderEvent.TabSelected(tab)) },
                                icon = { TabIcon(tab, current.unreadErrors) },
                                label = { Text(tab.label) },
                            )
                        }
                    }
                    VerticalDivider()
                }
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    when (current.tab) {
                        BuilderTab.OVERVIEW -> OverviewTab(state = current, onPickProject = onPickProject)
                        BuilderTab.PROJECT -> ProjectTab(state = current, onPickProject = onPickProject)
                        BuilderTab.BUILD -> BuildTab(
                            state = current,
                            onPickProject = onPickProject,
                            onSaveArtifact = onSaveArtifact,
                            onExportPipeline = onExportPipeline,
                        )
                        BuilderTab.TOOLCHAIN -> ToolchainTab(state = current)
                        BuilderTab.LOGS -> LogsTab(state = current)
                        BuilderTab.SETTINGS -> SettingsTab(state = current)
                    }
                }
            }
        }
        if (settingsOpen) {
            ModalBottomSheet(onDismissRequest = { settingsOpen = false }) {
                Column(Modifier.navigationBarsPadding()) {
                    SettingsTab(state = current)
                }
            }
        }
        if (aboutOpen) {
            ModalBottomSheet(onDismissRequest = { aboutOpen = false }) {
                Column(Modifier.navigationBarsPadding()) {
                    AboutContent(onClose = { aboutOpen = false })
                }
            }
        }
    }
}

/** 页签图标；日志页签带未读错误数角标。 */
@Composable
private fun TabIcon(tab: BuilderTab, unreadErrors: Int) {
    val icon: ImageVector = when (tab) {
        BuilderTab.OVERVIEW -> Icons.Filled.Home
        BuilderTab.PROJECT -> Icons.Filled.Create
        BuilderTab.BUILD -> Icons.Filled.PlayArrow
        BuilderTab.TOOLCHAIN -> Icons.Filled.Build
        BuilderTab.LOGS -> Icons.Filled.List
        BuilderTab.SETTINGS -> Icons.Filled.Settings
    }
    if (tab == BuilderTab.LOGS && unreadErrors > 0) {
        BadgedBox(badge = { Badge { Text(unreadErrors.coerceAtMost(99).toString()) } }) {
            Icon(icon, contentDescription = null)
        }
    } else {
        Icon(icon, contentDescription = null)
    }
}

/** 「关于」内容：版本、主壳 API 与运行环境依赖（底部弹层使用）。 */
@Composable
internal fun AboutContent(onClose: () -> Unit) {
    val context = LocalContext.current
    val version = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
            .getOrNull()
            .orEmpty()
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
        Text("应用构建器", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(4.dp))
        Text(
            text = "应用构建器只负责编排：运行环境、授权与资产管线都由「Linux 运行环境」插件提供，并经主壳中介取得受限会话。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        HorizontalDivider()
        // N-APR-001 · 外观同步状态条（三态诚实展示：已同步 / 同步中 / 未跟随 + 错误码）。
        com.abyss.plugin.appbuilder.appearance.AppearanceStatusChip(
            client = com.abyss.plugin.appbuilder.appearance.AppearanceClientHub.shared,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        InfoRow(label = "版本", value = version)
        InfoRow(label = "主壳 API", value = "HOST_API ${PluginContract.HOST_API_VERSION}")
        InfoRow(label = "运行环境依赖", value = "Linux 运行环境 · ${PluginContract.CAPABILITY_LINUX_RUNTIME_V1}")
        InfoRow(label = "构建路径", value = "Anpyra / aapt2 + 固定壳 / Gradle")
        TextButton(onClick = onClose, modifier = Modifier.padding(top = 8.dp)) {
            Text("关闭")
        }
        Spacer(Modifier.height(16.dp))
    }
}

/** 顶栏副标题：运行环境状态的一句话概括。 */
private fun runtimeHeadline(state: BuilderState): String = when (val runtime = state.runtime) {
    is RuntimeStatus.Checking -> "正在检测运行环境…"
    is RuntimeStatus.DependencyMissing -> "运行环境插件未安装"
    is RuntimeStatus.UpgradeNeeded -> "运行环境插件需要升级"
    is RuntimeStatus.HostTooOld -> "主壳版本过旧"
    is RuntimeStatus.AuthorizationNeeded -> "等待为运行环境授权"
    is RuntimeStatus.Preparing -> "运行环境组件安装中"
    is RuntimeStatus.PlatformLimited -> "运行环境受系统限制"
    is RuntimeStatus.Ready -> "运行环境 ${runtime.pluginVersion} 已就绪"
    is RuntimeStatus.Unavailable -> "运行环境暂不可用"
}
