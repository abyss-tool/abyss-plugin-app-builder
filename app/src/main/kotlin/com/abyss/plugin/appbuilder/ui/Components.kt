package com.abyss.plugin.appbuilder.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.abyss.plugin.appbuilder.runtime.StageStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// N-APR-001：本文件原 BuilderTheme（自带动态取色 / 内置双色板）已由
// appearance/AbyssAppearanceTheme.kt 接管（宿主外观快照唯一事实源）；旧入口
// 删除以防双事实源（门禁 tools/appearance_follow_gate.py M3）。

/** 空状态：圆形底色图标 + 标题 + 说明 +（可选）操作，用于尚无内容或尚未就绪的页面。 */
@Composable
internal fun EmptyState(
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .size(104.dp)
                    .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f), CircleShape),
            )
            Box(
                Modifier
                    .size(84.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(40.dp),
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (action != null) {
            Spacer(Modifier.height(16.dp))
            action()
        }
    }
}

/** 分组小标题。 */
@Composable
internal fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier.padding(start = 4.dp, top = 12.dp, bottom = 4.dp),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
    )
}

/** 「标签 + 取值」一行（产物信息、关于信息）。 */
@Composable
internal fun InfoRow(label: String, value: String, monospaceValue: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = if (monospaceValue) {
                MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
            } else {
                MaterialTheme.typography.bodyMedium
            },
            textAlign = TextAlign.End,
            modifier = Modifier.weight(2f),
        )
    }
}

/** 状态标签（不可点击；用于阶段状态、握手清单等）。 */
@Composable
internal fun StatusPill(text: String, container: Color, content: Color) {
    Surface(color = container, contentColor = content, shape = RoundedCornerShape(8.dp)) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

/** 阶段状态图标：未开始（空心圆）/ 进行中（转圈）/ 完成 / 失败 / 跳过。 */
@Composable
internal fun StageIcon(status: StageStatus, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    when (status) {
        StageStatus.PENDING -> Box(
            Modifier
                .size(16.dp)
                .border(1.5.dp, colors.outline, CircleShape),
        )
        StageStatus.RUNNING -> CircularProgressIndicator(
            modifier = modifier.size(16.dp),
            strokeWidth = 2.dp,
        )
        StageStatus.DONE -> Icon(
            imageVector = Icons.Filled.Check,
            contentDescription = "已完成",
            tint = colors.primary,
            modifier = modifier.size(18.dp),
        )
        StageStatus.FAILED -> Icon(
            imageVector = Icons.Filled.Close,
            contentDescription = "失败",
            tint = colors.error,
            modifier = modifier.size(18.dp),
        )
        StageStatus.SKIPPED -> Box(
            Modifier
                .size(16.dp)
                .border(1.dp, colors.outlineVariant, CircleShape),
        )
    }
}

/** 文件大小（B / KB / MB）。 */
internal fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

/** 耗时（毫秒 / 秒 / 分秒）。 */
internal fun formatDuration(ms: Long): String {
    val totalSeconds = ms / 1000
    return when {
        ms < 1000 -> "$ms 毫秒"
        totalSeconds < 60 -> "$totalSeconds 秒"
        else -> "${totalSeconds / 60} 分 ${totalSeconds % 60} 秒"
    }
}

/** 一天中的时刻（HH:mm）。 */
internal fun formatClock(epochMs: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(epochMs))
