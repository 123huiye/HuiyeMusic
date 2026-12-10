package com.songguomusic.app.update

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Feedback remains page-owned even while a lazy list has disposed the visible card. */
@Composable
internal fun rememberUpdateBackupActionsContent(
    modifier: Modifier = Modifier,
    ink: Color = MaterialTheme.colorScheme.onSurface,
    muted: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    compact: Boolean = false,
    buttonContainerColor: Color = ink.copy(alpha = 0.08f),
    buttonBorderColor: Color = muted.copy(alpha = 0.24f),
): @Composable () -> Unit {
    val context = LocalContext.current
    var feedback by remember { mutableStateOf<String?>(null) }
    var failedLink by remember { mutableStateOf<String?>(null) }
    val copyLink: (String) -> Unit = { url ->
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: error("Clipboard unavailable")
        clipboard.setPrimaryClip(ClipData.newPlainText("HuiyeMusic备用下载", url))
    }
    val openExternal: (String) -> Unit = { url ->
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
    val downloadNotice = "网页下载不经过 App 内校验；仅使用官方目录正式包。测试版不能覆盖，请勿卸载或清除数据。"
    return {
        Column(modifier.testTag("update_backup_downloads"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "备用下载",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = ink,
            )
            Text(
                "GitHub 无法连接时，可通过蓝奏云或夸克网盘下载。",
                style = MaterialTheme.typography.bodySmall,
                color = muted,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                UpdateActionButton(
                    label = "蓝奏云",
                    onClick = {
                        failedLink = UPDATE_BACKUP_SHARE_TEXT
                        feedback = when (UpdateBackupPolicy.open(
                            openExternal = openExternal,
                            copyLink = copyLink,
                        )) {
                            BackupActionResult.OPENED -> null
                            BackupActionResult.COPIED -> "无法打开浏览器，蓝奏云链接和提取码已复制。"
                            BackupActionResult.UNAVAILABLE -> "无法打开或复制，请手动使用下方链接。"
                        }
                    },
                    modifier = Modifier.weight(1f),
                    containerColor = buttonContainerColor,
                    borderColor = buttonBorderColor,
                    contentColor = ink,
                )
                UpdateActionButton(
                    label = "夸克网盘",
                    onClick = {
                        failedLink = UPDATE_QUARK_SHARE_URL
                        feedback = when (UpdateBackupPolicy.openQuark(openExternal, copyLink)) {
                            BackupActionResult.OPENED -> null
                            BackupActionResult.COPIED -> "无法打开浏览器，夸克链接已复制。"
                            BackupActionResult.UNAVAILABLE -> "无法打开或复制，请手动使用下方链接。"
                        }
                    },
                    modifier = Modifier.weight(1f),
                    containerColor = buttonContainerColor,
                    borderColor = buttonBorderColor,
                    contentColor = ink,
                )
            }
            Text(
                "蓝奏云无需登录 · 提取码 $UPDATE_BACKUP_EXTRACTION_CODE（复制时附带）",
                style = MaterialTheme.typography.bodySmall,
                color = muted,
            )
            // Keep installation guidance in fallback dialogs, not the settings cards.
            if (compact) {
                Text(downloadNotice, style = MaterialTheme.typography.bodySmall, color = muted)
            }
            feedback?.let { message ->
                Text(message, style = MaterialTheme.typography.bodySmall, color = ink)
                if (message.contains("下方链接")) {
                    Text(failedLink.orEmpty(), style = MaterialTheme.typography.bodySmall, color = ink)
                }
            }
        }
    }
}
