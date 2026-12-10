package com.songguomusic.app.ui.screens.mine

import com.songguomusic.app.ui.components.glassDismissAction
import com.songguomusic.app.ui.components.glassCommittedAction
import com.songguomusic.app.ui.components.GlassPanelMotion
import com.songguomusic.app.ui.components.LocalGlassPanelMotion
import androidx.compose.runtime.CompositionLocalProvider
import android.graphics.BitmapFactory
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import com.songguomusic.app.ui.components.PageHeaderMetrics
import androidx.compose.material3.MaterialTheme
import com.songguomusic.app.ui.theme.SongOutlinedTextField as OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.update.UpdateActionButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.plugins.PluginLoginRequest
import com.songguomusic.app.data.remote.PlatformQrLoginTicket
import com.songguomusic.app.data.remote.PlatformQrLoginType
import com.songguomusic.app.data.remote.KugouClientEdition
import com.songguomusic.app.data.remote.QrLoginTicket
import com.songguomusic.app.ui.components.GlassIconButton
import com.songguomusic.app.ui.components.GlassPressKind
import com.songguomusic.app.ui.components.rememberGlassIconIndication
import com.songguomusic.app.ui.components.clearLiquidGlass
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.LocalRootCardSlotBridge
import com.songguomusic.app.ui.components.LocalRootAccountChildBackdrop
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.LocalGlassDarkInk
import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.LocalPopupCoverBackdrop
import com.songguomusic.app.ui.components.NeteaseQrCode
import com.songguomusic.app.ui.components.PlatformLogo
import com.songguomusic.app.ui.components.SoftLiquidActiveTint
import com.songguomusic.app.ui.components.platformVisualStyle
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.screens.playlist.TopBarMorphGlass
import com.songguomusic.app.ui.screens.plugins.PluginLoginPromptContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Composable
internal fun QqLoginChoiceContent(
    onSelect: (PlatformQrLoginType) -> Unit,
    onDismiss: () -> Unit,
) {
    AccountLoginContent(
        source = MusicSource.QQ,
        onDismiss = onDismiss,
        iconOnlyBack = true,
    ) {
        PlatformLoginChoice("使用手机 QQ", "account_qq_phone") { onSelect(PlatformQrLoginType.QQ) }
        HorizontalDivider(Modifier.padding(horizontal = 18.dp),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = .12f))
        PlatformLoginChoice("使用微信", "account_qq_wechat") { onSelect(PlatformQrLoginType.QQ_WECHAT) }
    }
}

@Composable
internal fun NeteaseLoginChoiceContent(
    onQrLogin: () -> Unit,
    onPhoneLogin: () -> Unit,
    onDismiss: () -> Unit,
) {
    AccountLoginContent(source = MusicSource.NETEASE, onDismiss = onDismiss, iconOnlyBack = true) {
        PlatformLoginChoice("扫码登录（网易云 App）", "account_netease_qr") { onQrLogin() }
        HorizontalDivider(Modifier.padding(horizontal = 18.dp),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = .12f))
        PlatformLoginChoice("手机号验证码登录", "account_netease_phone") { onPhoneLogin() }
    }
}

@Composable
internal fun KugouLoginChoiceContent(
    onSelect: (PlatformQrLoginType) -> Unit,
    savedEditions: Set<KugouClientEdition>,
    savedStatus: String,
    onUseSaved: (KugouClientEdition) -> Unit,
    onPhoneLogin: () -> Unit,
    onDismiss: () -> Unit,
) {
    AccountLoginContent(source = MusicSource.KUGOU, onDismiss = onDismiss, iconOnlyBack = true) {
        // 只保留概念版：普通版酷狗的登录与音源已移除。
        PlatformLoginChoice("酷狗概念版扫码登录", "account_kugou_concept") { onSelect(PlatformQrLoginType.KUGOU_CONCEPT) }
        HorizontalDivider(Modifier.padding(horizontal = 18.dp),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = .12f))
        PlatformLoginChoice("手机号验证码登录", "account_kugou_phone") { onPhoneLogin() }
        savedEditions.forEach { edition ->
            PlatformLoginChoice("使用已登录的${edition.displayName}", "account_kugou_saved_${edition.storedValue}") {
                onUseSaved(edition)
            }
        }
        if (savedStatus.isNotBlank()) {
            Text(savedStatus, Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * 通用「手机号 + 短信验证码」登录表单，供各音源共用。
 *
 * 酷狗概念版链路（时音 services/login.rs）：
 * `/v7/send_mobile_code` → `/v7/login_by_verifycode` → 自动补全会话。
 * 网易云链路：`/weapi/sms/captcha` → `/weapi/login/cellphone`。
 */
@Composable
internal fun PhoneCodeLoginContent(
    source: MusicSource,
    phoneHint: String,
    tagPrefix: String,
    status: String,
    busy: Boolean,
    accounts: List<Pair<String, String>>,
    onSendCode: (String) -> Unit,
    onSubmit: (String, String, String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var mobile by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf<String?>(null) }
    AccountLoginContent(source = source, onDismiss = onDismiss, iconOnlyBack = true) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) {
            OutlinedTextField(
                value = mobile,
                onValueChange = { mobile = it.filter(Char::isDigit).take(11) },
                modifier = Modifier.fillMaxWidth().testTag("${tagPrefix}_phone_input"),
                label = { Text("手机号") },
                placeholder = { Text(phoneHint) },
                singleLine = true,
                enabled = !busy,
            )
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it.filter(Char::isDigit).take(6) },
                    modifier = Modifier.weight(1f).testTag("${tagPrefix}_code_input"),
                    label = { Text("验证码") },
                    singleLine = true,
                    enabled = !busy,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                    ),
                )
                Spacer(Modifier.width(10.dp))
                AccountActionCapsule(
                    label = "获取验证码",
                    tag = "${tagPrefix}_send_code",
                    enabled = !busy && mobile.length == 11,
                    onClick = { onSendCode(mobile) },
                )
            }
            if (accounts.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text("该手机号绑定了多个账号，请选择一个：",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                accounts.forEach { (userId, nickname) ->
                    AccountActionCapsule(
                        label = nickname.ifBlank { userId },
                        tag = "${tagPrefix}_account_$userId",
                        ink = if (chosen == userId) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface,
                        onClick = { chosen = userId },
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            AccountActionCapsule(
                label = if (busy) "登录中…" else "登录",
                tag = "${tagPrefix}_phone_submit",
                enabled = !busy && mobile.length == 11 && code.length >= 4 &&
                    (accounts.isEmpty() || chosen != null),
                onClick = { onSubmit(mobile, code, chosen) },
            )
            if (status.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(status, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun KugouPhoneLoginContent(
    status: String,
    busy: Boolean,
    accounts: List<Pair<String, String>>,
    onSendCode: (String) -> Unit,
    onSubmit: (String, String, String?) -> Unit,
    onDismiss: () -> Unit,
) = PhoneCodeLoginContent(
    source = MusicSource.KUGOU,
    phoneHint = "酷狗概念版注册手机号",
    tagPrefix = "kugou",
    status = status,
    busy = busy,
    accounts = accounts,
    onSendCode = onSendCode,
    onSubmit = onSubmit,
    onDismiss = onDismiss,
)

@Composable
internal fun NeteasePhoneLoginContent(
    status: String,
    busy: Boolean,
    onSendCode: (String) -> Unit,
    onSubmit: (String, String) -> Unit,
    onDismiss: () -> Unit,
) = PhoneCodeLoginContent(
    source = MusicSource.NETEASE,
    phoneHint = "网易云注册手机号",
    tagPrefix = "netease",
    status = status,
    busy = busy,
    accounts = emptyList(),
    onSendCode = onSendCode,
    onSubmit = { mobile, code, _ -> onSubmit(mobile, code) },
    onDismiss = onDismiss,
)

@Composable
internal fun PlatformQrLoginContent(
    type: PlatformQrLoginType,
    ticket: PlatformQrLoginTicket?,
    status: String,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val title = when (type) {
        PlatformQrLoginType.QQ -> "QQ 扫码登录"
        PlatformQrLoginType.QQ_WECHAT -> "微信扫码登录 QQ 音乐"
        PlatformQrLoginType.KUGOU -> "酷狗音乐扫码登录"
        PlatformQrLoginType.KUGOU_CONCEPT -> "酷狗概念版扫码登录"
        PlatformQrLoginType.QISHUI -> "汽水音乐扫码登录"
    }
    val source = when (type) {
        PlatformQrLoginType.QQ, PlatformQrLoginType.QQ_WECHAT -> MusicSource.QQ
        PlatformQrLoginType.KUGOU, PlatformQrLoginType.KUGOU_CONCEPT -> MusicSource.KUGOU
        PlatformQrLoginType.QISHUI -> MusicSource.QISHUI
    }
    val accent = platformVisualStyle(source).accentColor
    AccountLoginContent(
        source = source,
        onDismiss = onDismiss,
        onRefresh = onRefresh,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            PlatformQrGlassPane(accent = accent) {
                when {
                    ticket == null -> CircularProgressIndicator(
                        modifier = Modifier.size(34.dp),
                        color = accent,
                        strokeWidth = 2.6.dp,
                    )
                    ticket.image != null -> {
                        key(ticket.id) {
                            val bytes = ticket.image
                            val decoded by produceState<Pair<Boolean, androidx.compose.ui.graphics.ImageBitmap?>>(false to null) {
                                val bitmap = withContext(Dispatchers.Default) {
                                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                                }
                                value = true to bitmap
                            }
                            val bitmap = decoded.second
                            when {
                                !decoded.first -> CircularProgressIndicator(
                                    modifier = Modifier.size(34.dp), color = accent, strokeWidth = 2.6.dp,
                                )
                                bitmap != null -> Image(
                                    bitmap = bitmap,
                                    contentDescription = "$title 二维码",
                                    modifier = Modifier
                                        .size(226.dp)
                                        .clip(RoundedCornerShape(18.dp)),
                                )
                                else -> Text("二维码图片解析失败", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    !ticket.qrContent.isNullOrBlank() -> NeteaseQrCode(
                        content = ticket.qrContent,
                        modifier = Modifier.clip(RoundedCornerShape(18.dp)),
                        contentDescription = "$title 二维码",
                    )
                }
            }
            PlatformLoginStatus(status, accent)
        }
    }
}

@Composable
internal fun AccountLoginContent(
    source: MusicSource,
    onDismiss: () -> Unit,
    onRefresh: (() -> Unit)? = null,
    refreshing: Boolean = false,
    qrActions: Boolean = onRefresh != null,
    iconOnlyBack: Boolean = false,
    name: String = platformVisualStyle(source).displayName,
    content: @Composable ColumnScope.() -> Unit,
) {
    val slot = LocalRootCardSlotBridge.current
    val firstRowHeight = with(LocalDensity.current) { 52.dp.roundToPx() }
    CompositionLocalProvider(LocalGlassPanelMotion provides null) {
        Column(Modifier.fillMaxWidth().heightIn(max = 540.dp).testTag("account_login_content")
            .semantics { paneTitle = name }) {
            Row(
                Modifier.fillMaxWidth().onSizeChanged {
                    slot?.accountHeadingSize = it
                    slot?.accountHeaderHeight = it.height
                }.padding(start = 18.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PlatformLogo(source = source, modifier = Modifier.size(27.dp))
                Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (qrActions && onRefresh != null) {
                    AccountQrActions(onRefresh, onDismiss, refreshEnabled = !refreshing)
                } else if (iconOnlyBack) {
                    AccountLoginBackIcon(onDismiss)
                } else {
                    if (onRefresh != null) AccountActionCapsule("刷新", "account_login_refresh",
                        enabled = !refreshing, onClick = onRefresh)
                    AccountActionCapsule("返回", "account_login_back", onClick = onDismiss)
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f))
            Column(Modifier.fillMaxWidth()
                .onSizeChanged { slot?.accountFirstRowHeight = it.height.coerceAtMost(firstRowHeight) }
                .verticalScroll(rememberScrollState()),
                content = content)
        }
    }
}

@Composable
private fun AccountLoginControlGlass(modifier: Modifier) {
    val source = LocalRootAccountChildBackdrop.current.takeIf { Build.VERSION.SDK_INT >= 31 }
    val slot = LocalRootCardSlotBridge.current
    DisposableEffect(slot, source) {
        val release = if (source != null) slot?.retainMaterialBackdrop() else null
        onDispose { release?.invoke() }
    }
    CompositionLocalProvider(LocalGlassBackgroundBackdrop provides source,
        LocalCoverBackdrop provides source, LocalPopupCoverBackdrop provides source) {
        ProvideSongChromePlaybackMaterial(source, dark = !LocalGlassDarkInk.current,
            reducedMotion = !LocalSongMotion.current.spatialMotionEnabled) {
            TopBarMorphGlass(modifier)
        }
    }
}

@Composable
private fun AccountLoginBackIcon(onBack: () -> Unit) {
    GlassIconButton(onClick = onBack, modifier = Modifier.size(PageHeaderMetrics.TouchSize)
        .testTag("account_login_back"), trackSource = false, elasticTap = true) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            AccountLoginControlGlass(Modifier.matchParentSize().padding(PageHeaderMetrics.ButtonSurfaceInset))
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回",
                modifier = Modifier.size(PageHeaderMetrics.IconSize), tint = MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun AccountQrActions(onRefresh: () -> Unit, onBack: () -> Unit, refreshEnabled: Boolean) {
    Box(Modifier.testTag("account_login_qr_actions")) {
        AccountLoginControlGlass(Modifier.matchParentSize().padding(PageHeaderMetrics.ButtonSurfaceInset)
            .testTag("account_login_qr_glass"))
        Row(verticalAlignment = Alignment.CenterVertically) {
            AccountQrIcon(Icons.Filled.Refresh, "刷新二维码", "account_login_refresh",
                onClick = onRefresh, enabled = refreshEnabled)
            AccountQrIcon(Icons.AutoMirrored.Filled.ArrowBack, "返回", "account_login_back", onClick = onBack)
        }
    }
}

@Composable
private fun AccountQrIcon(
    image: ImageVector,
    label: String,
    tag: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val ink = MaterialTheme.colorScheme.onSurface
    GlassIconButton(
        onClick = onClick,
        modifier = Modifier.size(PageHeaderMetrics.TouchSize).testTag(tag),
        enabled = enabled,
        trackSource = false,
        elasticTap = true,
    ) {
        Icon(image, contentDescription = label, tint = if (enabled) ink else ink.copy(alpha = .42f),
            modifier = Modifier.size(PageHeaderMetrics.IconSize))
    }
}

@Composable
internal fun AccountActionCapsule(
    label: String,
    tag: String,
    enabled: Boolean = true,
    ink: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(percent = 50)
    Box(
        Modifier.heightIn(min = 46.dp).testTag(tag)
            .clickable(null, rememberGlassIconIndication(GlassPressKind.Action, recordSourceAnchor = false),
                enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 5.dp)
            .clearLiquidGlass(shape, role = GlassRenderRole.CONTROL)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium,
            color = if (enabled) ink else ink.copy(alpha = .42f), maxLines = 1)
    }
}

@Composable
internal fun PluginAccountLoginContent(
    prompt: PluginLoginRequest?,
    pluginName: String?,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    AccountLoginContent(
        source = MusicSource.PLUGIN,
        name = pluginName ?: "插件音源",
        onDismiss = onDismiss,
        onRefresh = onRefresh,
        refreshing = prompt == null,
        qrActions = prompt == null || (prompt.options["qr"] as? JsonPrimitive)?.contentOrNull?.isNotBlank() == true,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            if (prompt == null) PlatformQrGlassPane(platformVisualStyle(MusicSource.PLUGIN).accentColor) {
                CircularProgressIndicator(Modifier.size(34.dp), strokeWidth = 2.6.dp)
            } else PluginLoginPromptContent(prompt, showQrInstructions = false)
        }
    }
}

@Composable
private fun PlatformLoginChoice(
    title: String,
    testTag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .testTag(testTag)
            .clickable(null, rememberGlassIconIndication(GlassPressKind.Row, recordSourceAnchor = false),
                role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(21.dp),
        )
    }
}

@Composable
private fun PlatformQrGlassPane(
    accent: Color,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(25.dp)
    Box(
        modifier = Modifier
            .size(254.dp)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(
                        Color.White.copy(alpha = 0.64f),
                        lerp(accent, Color.White, 0.88f).copy(alpha = 0.48f),
                    ),
                ),
            )
            .border(1.dp, Color.White.copy(alpha = 0.66f), shape)
            .padding(14.dp),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun PlatformLoginStatus(
    status: String,
    accent: Color,
) {
    if (status.isBlank() || status == "正在生成二维码…" || status == "等待扫码…" ||
        status.startsWith("请使用")) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 14.dp, start = 4.dp, end = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.84f)),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = status,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
internal fun PlaylistNameDialog(
    title: String,
    action: String,
    initial: String,
    glassColor: Color,
    onDismiss: () -> Unit,
    onPanelReady: ((GlassPanelMotion) -> (() -> Unit))? = null,
    onConfirm: (String) -> Unit,
) {
    var name by remember(initial) { mutableStateOf(initial) }
    LiquidGlassDialogFrame(
        title = title,
        song = null,
        glassColor = glassColor,
        onDismiss = onDismiss,
        onPanelReady = onPanelReady,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 18.dp),
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("歌单名称") },
                placeholder = {
                    Text(
                        "请输入歌单名称",
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.64f),
                    )
                },
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                shape = RoundedCornerShape(18.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = MaterialTheme.colorScheme.onSurface,
                    unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                    focusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    focusedContainerColor = Color.White.copy(alpha = 0.27f),
                    unfocusedContainerColor = Color.White.copy(alpha = 0.19f),
                    focusedBorderColor = SoftLiquidActiveTint.copy(alpha = 0.72f),
                    unfocusedBorderColor = Color.White.copy(alpha = 0.42f),
                    cursorColor = SoftLiquidActiveTint,
                ),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                UpdateActionButton(
                    label = "取消", onClick = glassDismissAction(onDismiss), modifier = Modifier.weight(1f),
                    containerColor = Color.White.copy(alpha = .08f),
                    borderColor = Color.White.copy(alpha = .28f), contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                UpdateActionButton(
                    label = action, onClick = glassCommittedAction { onConfirm(name.trim()) },
                    enabled = name.isNotBlank(), modifier = Modifier.weight(1f),
                    containerColor = SoftLiquidActiveTint.copy(alpha = .20f),
                    borderColor = SoftLiquidActiveTint.copy(alpha = .52f), contentColor = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

@Composable
internal fun ModularNeteaseLoginContent(
    ticket: QrLoginTicket?,
    status: String,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val source = MusicSource.NETEASE
    val accent = platformVisualStyle(source).accentColor
    AccountLoginContent(
        source = source,
        onDismiss = onDismiss,
        onRefresh = onRefresh,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            PlatformQrGlassPane(accent = accent) {
                if (ticket == null) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(34.dp),
                        color = accent,
                        strokeWidth = 2.6.dp,
                    )
                } else {
                    NeteaseQrCode(
                        content = ticket.url,
                        modifier = Modifier.clip(RoundedCornerShape(18.dp)),
                    )
                }
            }
            PlatformLoginStatus(status, accent)
        }
    }
}
