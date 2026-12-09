package com.songguomusic.app.ui.screens.mine

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.data.prefs.MineLayoutRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal data class SourceSwitcherPluginAccount(val nickname: String, val avatarUrl: String)

internal data class MusicSourceSwitcherState(
    val selection: String? = null,
    val loading: Boolean = false,
    val openingPluginId: String? = null,
    val error: String? = null,
    val accountRevision: Long = 0L,
)

/** Source selection is a persisted browsing preference. */
@HiltViewModel
internal class MusicSourceSwitcherViewModel @Inject constructor(
    private val layout: MineLayoutRepository,
    private val pluginsRepository: MusicPluginRepository,
) : ViewModel() {
    private val mutableState = MutableStateFlow(MusicSourceSwitcherState())
    val state = mutableState.asStateFlow()
    val plugins = pluginsRepository.store.plugins
    private var pendingSelection: String? = null
    private var initializationJob: Job? = null
    private var initialized = false
    private var saveJob: Job? = null
    private var openingJob: Job? = null
    private var retiringOpening: Job? = null
    private var openingRevision = 0L
    private var saveRevision = 0L

    init {
        viewModelScope.launch {
            layout.sourceSwitcherSelection.collect { selection ->
                if (pendingSelection == null || pendingSelection == selection) {
                    pendingSelection = null
                    mutableState.update { it.copy(selection = selection) }
                }
            }
        }
        viewModelScope.launch {
            pluginsRepository.accountChanges.collect {
                mutableState.update { state -> state.copy(accountRevision = state.accountRevision + 1) }
            }
        }
    }

    fun initialize() {
        if (initialized || initializationJob?.isActive == true) return
        mutableState.update { it.copy(loading = true, error = null) }
        initializationJob = viewModelScope.launch {
            try {
                pluginsRepository.initialize()
                initialized = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableState.update { it.copy(error = error.message ?: "音源列表加载失败，请重试") }
            } finally {
                mutableState.update { it.copy(loading = false) }
            }
        }
    }

    fun selectBuiltin(source: MusicSource) {
        cancelPendingOpen()
        saveSelection("builtin:${source.name}")
    }

    fun openPlugin(
        id: String,
        select: Boolean,
        beforeOpen: suspend () -> Unit = {},
        onReady: () -> Unit = {},
    ) {
        cancelPendingOpen()
        val previousOpening = retiringOpening
        val revision = ++openingRevision
        mutableState.update { it.copy(openingPluginId = id, error = null) }
        openingJob = viewModelScope.launch {
            try {
                previousOpening?.join()
                beforeOpen()
                pluginsRepository.initialize()
                val plugin = plugins.value.firstOrNull { it.manifest.id == id } ?: error("音源插件已移除")
                if (!plugin.enabled) pluginsRepository.setEnabled(id, true)
                pluginsRepository.capabilities(id)
                if (revision == openingRevision) {
                    if (select) saveSelection("plugin:$id")
                    onReady()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (revision == openingRevision) mutableState.update { it.copy(error = error.message ?: "音源打开失败，请重试") }
            } finally {
                if (revision == openingRevision) mutableState.update { it.copy(openingPluginId = null) }
            }
        }
    }

    fun cancelPendingOpen() {
        openingRevision++
        val previous = openingJob ?: retiringOpening?.takeUnless { it.isCompleted }
        previous?.cancel()
        retiringOpening = previous
        openingJob = null
        mutableState.update { it.copy(openingPluginId = null) }
    }

    fun dismissError() { mutableState.update { it.copy(error = null) } }

    fun pluginAccount(id: String): SourceSwitcherPluginAccount? = runCatching {
        if (!pluginsRepository.isSignedIn(id)) return@runCatching null
        val account = pluginsRepository.accountSnapshot(id)
        fun text(key: String) = (account?.get(key) as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
        SourceSwitcherPluginAccount(
            nickname = text("name") ?: text("nickname").orEmpty(),
            avatarUrl = text("imageUrl") ?: text("avatarUrl").orEmpty(),
        )
    }.getOrNull()

    private fun saveSelection(selection: String) {
        val revision = ++saveRevision
        pendingSelection = selection
        mutableState.update { it.copy(selection = selection, error = null) }
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            try {
                layout.setSourceSwitcherSelection(selection)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (revision == saveRevision) {
                    pendingSelection = null
                    mutableState.update { it.copy(error = "音源已选择，偏好保存未完成，请重试") }
                }
            }
        }
    }
}
