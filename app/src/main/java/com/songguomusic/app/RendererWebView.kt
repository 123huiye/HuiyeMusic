package com.songguomusic.app

import android.content.Context
import android.os.Build
import android.view.View
import android.webkit.WebView
import androidx.annotation.RequiresApi

internal fun createRendererWebView(context: Context): WebView =
    if (Build.VERSION.SDK_INT >= 35) RendererWebView(context) else WebView(context)

/** The visible window owner supplies its already-selected display rate. */
@RequiresApi(35)
internal class RendererWebView(context: Context) : WebView(context) {
    var highRefreshRateOverride = 0f
        set(value) {
            field = if (value.isFinite() && value > 0f) value else 0f
        }

    override fun setRequestedFrameRate(frameRate: Float) {
        val rate = if (frameRate == View.REQUESTED_FRAME_RATE_CATEGORY_HIGH && highRefreshRateOverride > 0f)
            highRefreshRateOverride else frameRate
        super.setRequestedFrameRate(rate)
    }
}
