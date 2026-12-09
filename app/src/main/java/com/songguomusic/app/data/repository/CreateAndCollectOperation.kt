package com.songguomusic.app.data.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class CreateAndCollectState(
    val name: String = "",
    val busy: Boolean = false,
    val created: Boolean = false,
    val complete: Boolean = false,
    val uncertainCreation: Boolean = false,
    val accountChanged: Boolean = false,
    val error: String? = null,
)

/** Keeps a confirmed server identity across add retries and blocks ambiguous create retries. */
internal class CreateAndCollectOperation<T>(
    private val account: suspend () -> String?,
    private val create: suspend (String, (T) -> Unit) -> Unit,
    private val add: suspend (T) -> Unit,
) {
    private val mutable = MutableStateFlow(CreateAndCollectState())
    val state = mutable.asStateFlow()
    private var target: T? = null
    private var owner: String? = null

    suspend fun submit(name: String) {
        if (state.value.busy || state.value.complete || state.value.uncertainCreation || state.value.accountChanged) return
        val normalized = name.trim()
        if (normalized.isEmpty()) { mutable.value = state.value.copy(error = "请输入歌单名称"); return }
        mutable.value = state.value.copy(busy = true, error = null, name = if (target == null) normalized else state.value.name)
        var sentCreate = false
        try {
            val active = account()
            if (active.isNullOrBlank()) { mutable.value = state.value.copy(error = "请先在音乐库登录对应平台账号"); return }
            if (owner != null && owner != active) {
                mutable.value = state.value.copy(accountChanged = true, error = "登录账号已改变，请返回歌单列表重新选择")
                return
            }
            owner = active
            if (target == null) {
                sentCreate = true
                create(normalized) { confirmed ->
                    target = confirmed
                    mutable.value = state.value.copy(created = true)
                }
                check(target != null) { "创建结果尚未确认" }
            }
            if (account() != owner) {
                mutable.value = state.value.copy(accountChanged = true, error = "登录账号已改变，歌曲尚未收藏，请返回歌单列表确认")
                return
            }
            add(checkNotNull(target))
            mutable.value = state.value.copy(complete = true)
        } catch (error: Exception) {
            val unknown = sentCreate && target == null
            mutable.value = state.value.copy(
                uncertainCreation = unknown,
                error = when {
                    target != null -> "歌单已创建，歌曲尚未确认收藏成功。可重试收藏，不会重复创建歌单。"
                    unknown -> "创建结果尚未确认，请返回歌单列表刷新后确认，避免重复创建。"
                    else -> "暂时无法读取账号，请稍后重试"
                },
            )
            if (error is CancellationException) throw error
        } finally {
            mutable.value = state.value.copy(busy = false)
        }
    }
}
