package com.songguomusic.app

import dagger.hilt.android.scopes.ActivityRetainedScoped
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

@ActivityRetainedScoped
class MainActivityStartState @Inject constructor() {
    private val mutableStarted = MutableStateFlow(false)
    val started = mutableStarted.asStateFlow()

    internal fun setStarted(started: Boolean) {
        mutableStarted.value = started
    }
}
