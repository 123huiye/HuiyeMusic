package com.songguomusic.app.ui.screens.catalog

import com.songguomusic.app.ui.theme.SongText as Text

import com.songguomusic.app.ui.theme.songTextColor
import com.songguomusic.app.ui.components.PageGlassIconButton
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.components.clearLiquidGlass
import com.songguomusic.app.ui.components.LocalLiquidGlassMaterialMode
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Matches the existing playlist search field, within the current glass card. */
@Composable
internal fun CatalogCardToolbar(
    title: String,
    secondary: String? = null,
    searchActive: Boolean,
    query: String,
    placeholder: String,
    onSearchActiveChange: ((Boolean) -> Unit)?,
    onQueryChange: (String) -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val close = {
        onQueryChange("")
        onSearchActiveChange?.invoke(false)
        keyboard?.hide()
        focusManager.clearFocus()
    }
    BackHandler(enabled = searchActive) { close() }
    LaunchedEffect(searchActive) { if (searchActive) focus.requestFocus() }
    Row(Modifier.fillMaxWidth().heightIn(min = PageHeaderMetrics.TouchSize).padding(start = 18.dp, end = 10.dp, top = 2.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (searchActive) {
            val shape = RoundedCornerShape(percent = 50)
            BasicTextField(
                value = query,
                onValueChange = { onQueryChange(it.take(200)) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = songTextColor(MaterialTheme.colorScheme.onSurface)),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); focusManager.clearFocus() }),
                modifier = Modifier.weight(1f).height(PageHeaderMetrics.ButtonSurfaceSize).focusRequester(focus)
                    .testTag("catalog-search-field").semantics { contentDescription = placeholder }
                    .clip(shape)
                    .then(if (LocalLiquidGlassMaterialMode.current != null) Modifier.clearLiquidGlass(
                        shape,
                        role = com.songguomusic.app.ui.glass.UiLayerSpec.FloatingControlRole,
                    )
                        else Modifier.background(Color.White.copy(alpha = 0.10f))
                            .border(1.dp, Color.White.copy(alpha = 0.46f), shape))
                    .padding(horizontal = 13.dp),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        inner()
                    }
                },
            )
            PageGlassIconButton(onClick = close) {
                Icon(Icons.Filled.Close, "关闭搜索", Modifier.size(PageHeaderMetrics.IconSize), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                secondary?.let { Text(it, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f), maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            if (onSearchActiveChange != null) PageGlassIconButton(onClick = { onSearchActiveChange(true) }) {
                Icon(Icons.Filled.Search, placeholder, Modifier.size(PageHeaderMetrics.IconSize), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            actions()
        }
    }
}

/** Search is over this artist's index, not a global search or merely the first loaded page.
 * Changing/closing the query cancels the debounce; disposing the card stops subsequent pages.
 * One already-started page can finish into the existing cache without changing the query. */
@Composable
internal fun CatalogSearchPagingEffect(query: String, loading: Boolean, error: String?, nextOffset: Int?, onLoadMore: () -> Unit) {
    var settled by remember { mutableStateOf("") }
    LaunchedEffect(query) {
        if (query.isNotBlank()) delay(350)
        settled = query
    }
    LaunchedEffect(query, settled, loading, error, nextOffset) {
        if (query == settled && shouldContinueCatalogSearch(query, loading, error, nextOffset != null)) onLoadMore()
    }
}

@Composable
internal fun CatalogSearchProgress(matches: Int, unit: String, incomplete: Boolean, error: String?, onRetry: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(catalogSearchSummary(matches, unit, incomplete, error), Modifier.weight(1f),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (error != null) TextButton(onClick = onRetry) { Text("重试") }
        else if (incomplete) CircularProgressIndicator(Modifier.padding(horizontal = 8.dp).size(14.dp), strokeWidth = 1.5.dp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun CatalogSearchEmpty(kind: String, incomplete: Boolean, error: String?) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(when {
            error != null -> "后续内容检索失败，请重试"
            incomplete -> "正在检索后续$kind…"
            else -> "没有找到匹配的$kind"
        }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
