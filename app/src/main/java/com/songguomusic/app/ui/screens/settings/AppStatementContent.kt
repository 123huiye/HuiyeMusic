package com.songguomusic.app.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.LocalGlassPanelMotion
import com.songguomusic.app.ui.components.glassCommittedAction
import com.songguomusic.app.ui.components.settingsDetailSurface
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.update.UpdateActionButton
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal data class AppStatementSection(
    val title: String,
    val body: String,
)

internal val AppStatementSections: List<AppStatementSection> = listOf(
    AppStatementSection(
        title = "仅供学习与技术交流",
        body = "HuiyeMusic 为个人项目，仅用于学习与技术交流，非任何音乐平台的官方客户端，也不隶属于任何音乐平台或公司。",
    ),
    AppStatementSection(
        title = "不提供音频资源",
        body = "软件本身不存储、不提供、不分发任何音频文件或曲库内容。",
    ),
    AppStatementSection(
        title = "不破解会员与付费限制",
        body = "不内置任何破解会员、绕过付费或盗版下载功能；播放、歌单、收藏与歌词均依赖你本人的平台账号权益或本地音频。请遵守各平台的服务条款与版权规则。",
    ),
    AppStatementSection(
        title = "全部数据仅存本机",
        body = "账号会话、聆听记录、歌单收藏与个人设置均仅保存在你的设备本地，不上传任何远程服务器。",
    ),
    AppStatementSection(
        title = "开源协议与上游来源",
        body = "HuiyeMusic 基于松果 SONG（SongTuT666/Songguo-SONG，GNU GPL-3.0）二次开发，界面与交互沿用其实现，酷狗概念版登录与数据接口另行重写。按 GPL-3.0 要求，本项目同样以 GPL-3.0 发布，并保留上游版权与许可声明；再分发时不得移除这些声明。",
    ),
    AppStatementSection(
        title = "开源引用与致谢",
        body = "沉浸页视觉与逐字歌词思路引用并适配自 Mineradio（GPL-3.0）；插件管理引用并兼容 MyGo 云音乐插件规范（不内置第三方插件）；实时液态玻璃基于 Kyant0/Backdrop（Apache-2.0）。",
    ),
)

private const val FirstLaunchStatementDialogKey = "first_launch_statement_dialog"

@HiltViewModel
class AppStatementViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
) : ViewModel() {
    // Null until DataStore emits its initial snapshot, avoiding a flash on subsequent launches.
    val acknowledged: StateFlow<Boolean?> = settingsRepository.appStatementAcknowledged
        .map<Boolean, Boolean?> { it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

    fun acknowledge() {
        viewModelScope.launch { settingsRepository.acknowledgeAppStatement() }
    }
}

@Composable
internal fun AppStatementSettingsContent(
    glassShape: Shape,
    onResetOnboarding: () -> Unit = {},
) {
    var guideResetDone by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_statement_content"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AppStatementSections.forEach { section ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .settingsDetailSurface(glassShape)
                    .padding(horizontal = 18.dp, vertical = 15.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = section.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = section.body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .settingsDetailSurface(glassShape)
                .padding(horizontal = 18.dp, vertical = 15.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "新手操作引导",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = if (guideResetDone) "已重置，回到主页、音乐库、藏馆或播放页时将重新显示操作小技巧。"
                else "如需重温主页编辑、3D CD 架、藏馆与沉浸舞台等隐性手势，可点击下方按钮重新开启。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            UpdateActionButton(
                label = if (guideResetDone) "已重新开启新手引导" else "重新显示新手引导",
                onClick = {
                    onResetOnboarding()
                    guideResetDone = true
                },
                enabled = !guideResetDone,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_reset_onboarding"),
                containerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                borderColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f),
                contentColor = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
internal fun FirstLaunchStatementDialog(
    glassColor: Color,
    onAcknowledge: () -> Unit,
) {
    LiquidGlassDialogFrame(
        title = "使用声明",
        song = null,
        glassColor = glassColor,
        onDismiss = {},
        showHeader = false,
        dismissEnabled = false,
        preserveBackdropColor = true,
        readingSurfaceBlurDp = 9f,
        buttonGlassExpansion = false,
        refractCardContent = false,
        motionSourceKey = FirstLaunchStatementDialogKey,
        overlayTag = "first_launch_statement_overlay",
        reopenInputAllowed = false,
        cardCenterYFraction = .5f,
        cardHorizontalPadding = 24.dp,
        cardCenterAboveIme = false,
        cardOpeningBounce = true,
    ) {
        val panel = LocalGlassPanelMotion.current
        val acceptsInput = panel?.closing != true && panel?.parentBackGestureActive != true
        val colors = MaterialTheme.colorScheme
        val confirm = glassCommittedAction(onAcknowledge)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 18.dp)
                .testTag("first_launch_statement_dialog"),
        ) {
            Text(
                text = "使用声明",
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
            )
            Text(
                text = "首次使用请先阅读以下说明",
                modifier = Modifier.padding(top = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AppStatementSections.forEach { section ->
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = section.title,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface,
                        )
                        Text(
                            text = section.body,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            UpdateActionButton(
                label = "我已知晓并继续",
                onClick = confirm,
                enabled = acceptsInput,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("first_launch_statement_confirm"),
                containerColor = colors.onSurface.copy(alpha = 0.14f),
                borderColor = colors.onSurface.copy(alpha = 0.24f),
                contentColor = colors.onSurface,
            )
        }
    }
}
