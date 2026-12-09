package com.songguomusic.app.ui.screens.settings

import com.songguomusic.app.ui.theme.SongText as Text

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.listening.ListeningRecordRepository
import com.songguomusic.app.data.listening.ListeningRecordState
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.ui.components.*
import com.songguomusic.app.ui.screens.home.ListeningCardPalette
import com.songguomusic.app.update.UpdateActionButton
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ListeningRecordViewModel @Inject constructor(
    private val records: ListeningRecordRepository,
    private val player: PlayerController,
) : ViewModel() {
    val state = records.controlState.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), ListeningRecordState())
    val failure = player.listeningRecordFailure
    var busy by mutableStateOf(false); private set
    var feedback by mutableStateOf(""); private set

    init { execute { records.initializeAndImportLegacy() } }

    fun setEnabled(enabled: Boolean) = execute {
        player.setListeningRecordingEnabled(enabled)
        feedback = if (enabled) "已开始记录" else "已暂停记录，已有记录保留"
    }

    fun retry() = execute {
        player.retryListeningRecords()
        feedback = "已重新尝试保存记录"
    }

    private fun execute(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        feedback = ""
        viewModelScope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                feedback = error.message?.takeIf { it.length <= 160 && it.any { c -> c in '\u4e00'..'\u9fff' } }
                    ?: "记录操作未完成，已有记录仍保留，请稍后重试"
            } finally { busy = false }
        }
    }
}

@Composable
internal fun rememberListeningRecordSectionContent(
    palette: ListeningCardPalette,
    buttonContainerColor: Color,
    buttonBorderColor: Color,
    viewModel: ListeningRecordViewModel = hiltViewModel(),
): @Composable () -> Unit {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val failure by viewModel.failure.collectAsStateWithLifecycle()
    val shape = RoundedCornerShape(22.dp)
    return {
        PlaybackSettingSwitch(
            title = "记录实际聆听",
            checked = state.recordingEnabled,
            tag = "settings_listening_recording",
            palette = palette,
            onChange = viewModel::setEnabled,
            enabled = state.migrationCompleted && !viewModel.busy,
        )
        if (failure != null || viewModel.busy || viewModel.feedback.isNotBlank()) {
            Column(
                Modifier.fillMaxWidth().settingsDetailSurface(shape, touchLight = false)
                    .padding(horizontal = 18.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (failure != null) {
                    Text("有聆听记录尚未保存", color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("listening_record_failure"))
                    UpdateActionButton("重试保存", viewModel::retry,
                        containerColor = buttonContainerColor, borderColor = buttonBorderColor,
                        contentColor = MaterialTheme.colorScheme.onSurface, enabled = !viewModel.busy)
                }
                if (viewModel.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (viewModel.feedback.isNotBlank()) Text(viewModel.feedback, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("listening_management_feedback"))
            }
        }
    }
}
