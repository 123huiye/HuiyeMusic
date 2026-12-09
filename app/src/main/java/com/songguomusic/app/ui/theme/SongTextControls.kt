@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.songguomusic.app.ui.theme

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField as MaterialOutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

/** Only text slots change; cursor, selection, icons, borders and containers are native values. */
internal fun songTextFieldColors(colors: TextFieldColors, custom: Color): TextFieldColors {
    if (!custom.isSpecified) return colors
    return colors.copy(
        focusedTextColor = resolveSongTextColor(colors.focusedTextColor, custom),
        unfocusedTextColor = resolveSongTextColor(colors.unfocusedTextColor, custom),
        disabledTextColor = resolveSongTextColor(colors.disabledTextColor, custom),
        errorTextColor = resolveSongTextColor(colors.errorTextColor, custom),
        focusedLabelColor = resolveSongTextColor(colors.focusedLabelColor, custom),
        unfocusedLabelColor = resolveSongTextColor(colors.unfocusedLabelColor, custom),
        disabledLabelColor = resolveSongTextColor(colors.disabledLabelColor, custom),
        errorLabelColor = resolveSongTextColor(colors.errorLabelColor, custom),
        focusedPlaceholderColor = resolveSongTextColor(colors.focusedPlaceholderColor, custom),
        unfocusedPlaceholderColor = resolveSongTextColor(colors.unfocusedPlaceholderColor, custom),
        disabledPlaceholderColor = resolveSongTextColor(colors.disabledPlaceholderColor, custom),
        errorPlaceholderColor = resolveSongTextColor(colors.errorPlaceholderColor, custom),
        focusedSupportingTextColor = resolveSongTextColor(colors.focusedSupportingTextColor, custom),
        unfocusedSupportingTextColor = resolveSongTextColor(colors.unfocusedSupportingTextColor, custom),
        disabledSupportingTextColor = resolveSongTextColor(colors.disabledSupportingTextColor, custom),
        errorSupportingTextColor = resolveSongTextColor(colors.errorSupportingTextColor, custom),
        focusedPrefixColor = resolveSongTextColor(colors.focusedPrefixColor, custom),
        unfocusedPrefixColor = resolveSongTextColor(colors.unfocusedPrefixColor, custom),
        disabledPrefixColor = resolveSongTextColor(colors.disabledPrefixColor, custom),
        errorPrefixColor = resolveSongTextColor(colors.errorPrefixColor, custom),
        focusedSuffixColor = resolveSongTextColor(colors.focusedSuffixColor, custom),
        unfocusedSuffixColor = resolveSongTextColor(colors.unfocusedSuffixColor, custom),
        disabledSuffixColor = resolveSongTextColor(colors.disabledSuffixColor, custom),
        errorSuffixColor = resolveSongTextColor(colors.errorSuffixColor, custom),
    )
}

private fun songInputTextStyle(style: TextStyle, custom: Color): TextStyle =
    if (custom.isSpecified && style.color.isSpecified) {
        style.copy(color = resolveSongTextColor(style.color, custom))
    } else style

/** Parameters and defaults match Material3 1.3.0's String overload. */
@Composable
internal fun SongOutlinedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    prefix: @Composable (() -> Unit)? = null,
    suffix: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    interactionSource: MutableInteractionSource? = null,
    shape: Shape = OutlinedTextFieldDefaults.shape,
    colors: TextFieldColors = OutlinedTextFieldDefaults.colors(),
) {
    val custom = LocalSongTextColor.current
    MaterialOutlinedTextField(
        value = value, onValueChange = onValueChange, modifier = modifier,
        enabled = enabled, readOnly = readOnly, textStyle = songInputTextStyle(textStyle, custom),
        label = label, placeholder = placeholder, leadingIcon = leadingIcon, trailingIcon = trailingIcon,
        prefix = prefix, suffix = suffix, supportingText = supportingText, isError = isError,
        visualTransformation = visualTransformation, keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions, singleLine = singleLine, maxLines = maxLines,
        minLines = minLines, interactionSource = interactionSource, shape = shape,
        colors = songTextFieldColors(colors, custom),
    )
}

@Composable
internal fun SongOutlinedTextField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    prefix: @Composable (() -> Unit)? = null,
    suffix: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    interactionSource: MutableInteractionSource? = null,
    shape: Shape = OutlinedTextFieldDefaults.shape,
    colors: TextFieldColors = OutlinedTextFieldDefaults.colors(),
) {
    val custom = LocalSongTextColor.current
    MaterialOutlinedTextField(
        value = value, onValueChange = onValueChange, modifier = modifier,
        enabled = enabled, readOnly = readOnly, textStyle = songInputTextStyle(textStyle, custom),
        label = label, placeholder = placeholder, leadingIcon = leadingIcon, trailingIcon = trailingIcon,
        prefix = prefix, suffix = suffix, supportingText = supportingText, isError = isError,
        visualTransformation = visualTransformation, keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions, singleLine = singleLine, maxLines = maxLines,
        minLines = minLines, interactionSource = interactionSource, shape = shape,
        colors = songTextFieldColors(colors, custom),
    )
}
