package com.abyss.plugin.appbuilder.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Create
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.abyss.plugin.appbuilder.BuilderController
import com.abyss.plugin.appbuilder.runtime.BuilderState
import com.abyss.plugin.appbuilder.precheck.ProjectProfile
import com.abyss.plugin.appbuilder.templates.M3ProjectTemplates
import com.abyss.plugin.appbuilder.templates.M3Template

/**
 * 项目页：选择目录后的自动识别结果（类型 / 应用名 / 包名 / 语言 / 模块 / 推荐路径 /
 * 所需环境），以及「新建 Material 3 项目」—— 用内置 M3 模板生成一个可直接构建的工程。
 */
@Composable
internal fun ProjectTab(state: BuilderState, onPickProject: () -> Unit) {
    val exportProject = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) BuilderController.exportProjectZip(uri)
    }
    val exportTemplate = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) {
            val pending = BuilderController.pendingTemplateExport ?: return@rememberLauncherForActivityResult
            BuilderController.exportTemplateZip(pending.first, pending.second, pending.third, uri)
            BuilderController.pendingTemplateExport = null
        }
    }
    var template by remember { mutableStateOf(M3Template.EMPTY) }
    var appName by remember { mutableStateOf("我的应用") }
    var packageName by remember { mutableStateOf("com.example.myapp") }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { SectionTitle("当前项目") }
        item {
            val project = state.project
            val profile: ProjectProfile? = BuilderController.profile
            if (project == null) {
                Card(Modifier.fillMaxWidth()) {
                    EmptyState(
                        icon = Icons.Filled.Create,
                        title = "还没有选择项目",
                        body = "选择项目目录后自动识别工程类型并推荐构建路径；也可以在下方用 Material 3 模板新建一个。",
                        action = { Button(onClick = onPickProject) { Text("选择项目目录") } },
                    )
                }
            } else {
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(project.displayName, style = MaterialTheme.typography.titleMedium)
                        if (profile != null) {
                            InfoRow(label = "类型", value = profile.type.label)
                            if (profile.packageName != null) InfoRow(label = "包名", value = profile.packageName, monospaceValue = true)
                            if (profile.languages.isNotEmpty()) InfoRow(label = "语言", value = profile.languages.joinToString(" / "))
                            InfoRow(label = "Compose", value = if (profile.usesCompose) "是" else "否")
                            if (profile.modules.isNotEmpty()) InfoRow(label = "模块", value = profile.modules.joinToString(", "), monospaceValue = true)
                            InfoRow(label = "推荐路径", value = profile.recommendedPath.title())
                            InfoRow(
                                label = "构建环境",
                                value = if (profile.requiredPackages.isEmpty()) "无需额外安装" else profile.requiredPackages.joinToString(" · "),
                                monospaceValue = true,
                            )
                            profile.notes.forEach { note ->
                                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        } else {
                            Text("正在识别工程类型……", style = MaterialTheme.typography.bodySmall)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = onPickProject) { Text("更换目录") }
                            TextButton(onClick = { BuilderController.clearProject() }) { Text("清除") }
                            OutlinedButton(onClick = { exportProject.launch("${project.displayName}.zip") }) { Text("导出工程 zip") }
                        }
                    }
                }
            }
        }

        item { SectionTitle("新建 Material 3 项目") }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "模板生成的是 Jetpack Compose + Material 3 工程（动态取色、深色模式、导航栏），工具链版本与本组织各仓库同源，CI 会把模板真实构建一次。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    M3Template.entries.forEach { option ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.RadioButton(
                                selected = template == option,
                                onClick = { template = option },
                            )
                            Column(Modifier.weight(1f)) {
                                Text(option.title, style = MaterialTheme.typography.bodyLarge)
                                Text(option.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    OutlinedTextField(
                        value = appName,
                        onValueChange = { appName = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("应用名") },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = packageName,
                        onValueChange = { packageName = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("包名（如 com.example.myapp）") },
                        singleLine = true,
                        isError = !M3ProjectTemplates.isPackageNameValid(packageName.trim().lowercase()),
                        supportingText = {
                            Text(
                                if (M3ProjectTemplates.isPackageNameValid(packageName.trim().lowercase())) "包名合法" else "至少两段、以字母开头、只含小写字母数字与下划线；不合法时将使用 com.example.app",
                            )
                        },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { BuilderController.createFromTemplate(template, appName, packageName) }) {
                            Icon(Icons.Filled.Create, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("生成并去构建")
                        }
                        OutlinedButton(onClick = {
                            val name = M3ProjectTemplates.sanitizeAppName(appName)
                            BuilderController.pendingTemplateExport = Triple(template, name, M3ProjectTemplates.sanitizePackageName(packageName))
                            exportTemplate.launch("$name-m3.zip")
                        }) { Text("仅导出工程 zip") }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

private fun com.abyss.plugin.appbuilder.precheck.ProjectShape.Path.title(): String = when (this) {
    com.abyss.plugin.appbuilder.precheck.ProjectShape.Path.ANPYRA -> "脚本构建（Anpyra）"
    com.abyss.plugin.appbuilder.precheck.ProjectShape.Path.AAPT2_SHELL -> "aapt2 + 固定壳"
    com.abyss.plugin.appbuilder.precheck.ProjectShape.Path.GRADLE -> "标准 Gradle"
}
