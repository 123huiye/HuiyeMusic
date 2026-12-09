package com.songguomusic.app.ui.glass

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.prefs.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class GlassTuningState(
    val configuration: GlassConfiguration = appGlassConfiguration(),
)

/** Loads the persisted liquid-glass configuration as the rendering source. */
@HiltViewModel
class GlassTuningViewModel @Inject constructor(private val settingsRepository: SettingsRepository) : ViewModel() {
    private val mutableState = MutableStateFlow(GlassTuningState())
    val state: StateFlow<GlassTuningState> = mutableState.asStateFlow()

    init {
        viewModelScope.launch {
            runCatching { settingsRepository.glassTuningDocument.first() }.getOrNull()?.let { saved ->
                mutableState.update { it.copy(configuration = saved.configuration) }
            }
        }
    }
}
