@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.abyss.plugin.appbuilder.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.abyss.plugin.appbuilder.BuilderController
import com.abyss.plugin.appbuilder.runtime.BuilderEvent
import com.abyss.plugin.appbuilder.runtime.BuilderState
import com.abyss.plugin.appbuilder.runtime.BuilderTab
import com.abyss.plugin.appbuilder.runtime.FaultAction
import com.abyss.plugin.appbuilder.runtime.RuntimeFault
import com.abyss.plugin.appbuilder.runtime.RuntimeStatus

/** 握手清单每一项的状态。 */
private enum class CheckState { OK, PENDING, UNKNOWN, FAILED }

/**
 * 概览页：运行环境状态主卡 → 握手清单（四项）→ 快捷入口 → 最近一次构建。
 */
@Composable
internal fun OverviewTab(state: BuilderState, onPickProject: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RuntimeStatusCard(state)
        SectionTitle("握手清单")
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column {
                ChecklistRow(title = "① 依赖解析", detail = dependencyDetail(state), check = dependencyCheck(state))
                HorizontalDivider()
                ChecklistRow(title = "② 授权引导", detail = "在「Linux 运行环境」内为它授权一次", check = authorizationCheck(state))
                HorizontalDivider()
                ChecklistRow(title = "③ 资产就绪", detail = "运行环境组件（用户空间与工具链）下载并安装", check = assetsCheck(state))
                HorizontalDivider()
                ChecklistRow(title = "④ 会话开启", detail = "构建时经主壳中介申请受限会话", check = sessionCheck(state))
            }
        }
        SectionTitle("快捷入口")
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AssistChip(
                onClick = onPickProject,
                label = { Text("选择项目") },
                leadingIcon = { Icon(Icons.Filled.Add, contentDescription = null) },
            )
            AssistChip(
                onClick = { BuilderController.dispatch(BuilderEvent.TabSelected(BuilderTab.LOGS)) },
                label = { Text("查看日志") },
                leadingIcon = { Icon(Icons.Filled.List, contentDescription = null) },
            )
            AssistChip(
                onClick = { BuilderController.dispatch(BuilderEvent.TabSelected(BuilderTab.SETTINGS)) },
                label = { Text("设置") },
                leadingIcon = { Icon(Icons.Filled.Settings, contentDescription = null) },
            )
            AssistChip(
                onClick = { BuilderController.openRuntime() },
                label = { Text("运行环境面板") },
                leadingIcon = { Icon(Icons.Filled.Build, contentDescription = null) },
            )
        }
        SectionTitle("最近一次构建")
        RecentBuildCard(state)
        Spacer(Modifier.size(8.dp))
    }
}

/** 运行环境状态主卡：图标、标题、说明、进度与按钮都随状态切换。 */
@Composable
internal fun RuntimeStatusCard(state: BuilderState) {
    val runtime = state.runtime
    when (runtime) {
        is RuntimeStatus.Checking -> HeroCard(
            icon = Icons.Filled.Refresh,
            title = "正在检测运行环境",
            body = "正在确认主壳、运行环境插件与组件的安装情况…",
            busy = true,
        )
        is RuntimeStatus.DependencyMissing -> HeroCard(
            icon = Icons.Filled.Build,
            title = "尚未安装运行环境",
            body = runtime.message,
            actions = {
                Button(onClick = { BuilderController.openHost() }) { Text("去插件中心") }
                TextButton(onClick = { BuilderController.refreshRuntime() }) { Text("重新检测") }
            },
        )
        is RuntimeStatus.UpgradeNeeded -> HeroCard(
            icon = Icons.Filled.Build,
            title = "运行环境需要升级",
            body = runtime.message,
            actions = {
                Button(onClick = { BuilderController.openRuntime() }) { Text("打开运行环境") }
                TextButton(onClick = { BuilderController.refreshRuntime() }) { Text("重新检测") }
            },
        )
        is RuntimeStatus.HostTooOld -> HeroCard(
            icon = Icons.Filled.Info,
            title = "主壳版本过旧",
            body = runtime.message,
            actions = {
                Button(onClick = { BuilderController.openHost() }) { Text("打开主壳") }
                TextButton(onClick = { BuilderController.refreshRuntime() }) { Text("重新检测") }
            },
        )
        is RuntimeStatus.AuthorizationNeeded -> HeroCard(
            icon = Icons.Filled.Lock,
            title = "等待授权",
            body = runtime.message,
            actions = {
                Button(onClick = { BuilderController.openRuntime() }) { Text("去授权") }
                TextButton(onClick = { BuilderController.refreshRuntime() }) { Text("重新检测") }
            },
        )
        is RuntimeStatus.Preparing -> HeroCard(
            icon = Icons.Filled.Build,
            title = "运行环境组件安装中",
            body = runtime.message +
                "。组件体积较大，安装期间可以离开本页；完成后回到这里点「重新检测」。" +
                "运行环境只提供「是否就绪」，没有百分比进度，所以这里不显示进度百分比。",
            busy = true,
            actions = {
                Button(onClick = { BuilderController.openRuntime() }) { Text("查看安装进度") }
                TextButton(onClick = { BuilderController.refreshRuntime() }) { Text("重新检测") }
            },
        )
        is RuntimeStatus.PlatformLimited -> HeroCard(
            icon = Icons.Filled.Warning,
            title = "运行环境受系统限制",
            body = runtime.message,
            actions = {
                Button(onClick = { BuilderController.openRuntime() }) { Text("打开运行环境") }
                TextButton(onClick = { BuilderController.refreshRuntime() }) { Text("重新检测") }
            },
        )
        is RuntimeStatus.Ready -> HeroCard(
            icon = Icons.Filled.Check,
            title = "运行环境已就绪",
            body = "Linux 运行环境 ${runtime.pluginVersion} 已就绪（检测于 ${formatClock(runtime.checkedAtEpochMs)}）。" +
                "选择项目目录即可开始构建。",
            actions = {
                Button(onClick = {
                    BuilderController.dispatch(BuilderEvent.TabSelected(BuilderTab.BUILD))
                }) { Text("选择项目并构建") }
            },
        )
        is RuntimeStatus.Unavailable -> HeroCard(
            icon = Icons.Filled.Warning,
            title = "运行环境暂不可用",
            body = runtime.fault.hint,
            actions = {
                when (runtime.fault.action) {
                    FaultAction.UPGRADE_HOST -> Button(onClick = { BuilderController.openHost() }) { Text("打开主壳") }
                    FaultAction.OPEN_RUNTIME, FaultAction.START_AUTH ->
                        Button(onClick = { BuilderController.openRuntime() }) { Text("打开运行环境") }
                    else -> Unit
                }
                TextButton(onClick = { BuilderController.refreshRuntime() }) { Text("重新检测") }
            },
        )
    }
}

/** 状态主卡的统一版式：圆形底色图标 + 标题与说明 +（可选）不定进度条 + 操作按钮。 */
@Composable
private fun HeroCard(
    icon: ImageVector,
    title: String,
    body: String,
    busy: Boolean = false,
    actions: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(
                    Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(colors.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(icon, contentDescription = null, tint = colors.onPrimaryContainer)
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.size(4.dp))
                    Text(
                        text = body,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            if (busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (actions != null) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    content = actions,
                )
            }
        }
    }
}

/** 通用操作按钮：实心或描边。 */
@Composable
internal fun ActionButton(label: String, filled: Boolean = false, onClick: () -> Unit) {
    if (filled) {
        Button(onClick = onClick) { Text(label) }
    } else {
        OutlinedButton(onClick = onClick) { Text(label) }
    }
}

/** 握手清单的一行：状态图标 + 标题 + 说明 + 状态标签。 */
@Composable
private fun ChecklistRow(title: String, detail: String, check: CheckState) {
    val colors = MaterialTheme.colorScheme
    val (icon, tint) = when (check) {
        CheckState.OK -> Icons.Filled.Check to colors.primary
        CheckState.PENDING -> Icons.Filled.Refresh to colors.tertiary
        CheckState.UNKNOWN -> Icons.Filled.Info to colors.onSurfaceVariant
        CheckState.FAILED -> Icons.Filled.Close to colors.error
    }
    val (label, container, content) = when (check) {
        CheckState.OK -> Triple("已完成", colors.primaryContainer, colors.onPrimaryContainer)
        CheckState.PENDING -> Triple("待处理", colors.tertiaryContainer, colors.onTertiaryContainer)
        CheckState.UNKNOWN -> Triple("待确认", colors.surfaceContainerHighest, colors.onSurfaceVariant)
        CheckState.FAILED -> Triple("未通过", colors.errorContainer, colors.onErrorContainer)
    }
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(detail) },
        leadingContent = { Icon(icon, contentDescription = null, tint = tint) },
        trailingContent = { StatusPill(text = label, container = container, content = content) },
    )
}

private fun dependencyDetail(state: BuilderState): String {
    val probe = BuilderController.hostProbe
    return when {
        !probe.hostInstalled -> "未检测到「深渊工具」主壳"
        !probe.linuxPluginInstalled -> "「Linux 运行环境」尚未安装"
        else -> "「Linux 运行环境」${probe.linuxPluginVersion.orEmpty()} 已安装"
    }
}

private fun dependencyCheck(state: BuilderState): CheckState {
    val probe = BuilderController.hostProbe
    return when {
        !probe.hostInstalled || !probe.linuxPluginInstalled -> CheckState.FAILED
        state.runtime is RuntimeStatus.UpgradeNeeded -> CheckState.PENDING
        else -> CheckState.OK
    }
}

private fun authorizationCheck(state: BuilderState): CheckState {
    val snapshot = state.snapshot ?: return CheckState.UNKNOWN
    return if (snapshot.shizukuState == "GRANTED") CheckState.OK else CheckState.PENDING
}

private fun assetsCheck(state: BuilderState): CheckState {
    val snapshot = state.snapshot ?: return CheckState.UNKNOWN
    return if (snapshot.assetsReady) CheckState.OK else CheckState.PENDING
}

private fun sessionCheck(state: BuilderState): CheckState = when (state.result) {
    is com.abyss.plugin.appbuilder.runtime.BuildResult.Success -> CheckState.OK
    is com.abyss.plugin.appbuilder.runtime.BuildResult.Failure -> CheckState.FAILED
    else -> if (state.build != null) CheckState.PENDING else CheckState.UNKNOWN
}

/** 最近一次构建：成功 / 失败 / 取消的摘要，或空状态。 */
@Composable
private fun RecentBuildCard(state: BuilderState) {
    val result = state.result
    when (result) {
        is com.abyss.plugin.appbuilder.runtime.BuildResult.Success -> Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("构建成功", style = MaterialTheme.typography.titleSmall)
                Text(
                    text = "${result.artifact.fileName} · ${formatBytes(result.artifact.sizeBytes)} · 耗时 ${formatDuration(result.durationMs)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { BuilderController.dispatch(BuilderEvent.TabSelected(BuilderTab.BUILD)) }) {
                    Text("查看产物")
                }
            }
        }
        is com.abyss.plugin.appbuilder.runtime.BuildResult.Failure -> Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("构建失败", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.error)
                Text(
                    text = result.fault.hint,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { BuilderController.dispatch(BuilderEvent.TabSelected(BuilderTab.BUILD)) }) {
                    Text("查看详情")
                }
            }
        }
        is com.abyss.plugin.appbuilder.runtime.BuildResult.Cancelled -> Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("构建已取消", style = MaterialTheme.typography.titleSmall)
                Text(
                    text = "停在阶段：${result.stageTitle ?: "开始之前"}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { BuilderController.dispatch(BuilderEvent.TabSelected(BuilderTab.BUILD)) }) {
                    Text("重新构建")
                }
            }
        }
        null -> Card(Modifier.fillMaxWidth()) {
            EmptyState(
                icon = Icons.Filled.Build,
                title = "还没有构建记录",
                body = "运行环境就绪后，选择项目目录即可开始第一次构建。",
                action = {
                    OutlinedButton(onClick = { BuilderController.dispatch(BuilderEvent.TabSelected(BuilderTab.BUILD)) }) {
                        Text("前往构建")
                    }
                },
            )
        }
    }
}
