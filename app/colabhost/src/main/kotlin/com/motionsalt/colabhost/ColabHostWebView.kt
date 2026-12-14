package com.motionsalt.colabhost

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature

@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class ColabHostWebView(
    context: Context,
) : WebView(context) {
    @Volatile
    var keepAliveActive: Boolean = false
        set(value) {
            field = value
            if (value) {
                runCatching {
                    onResume()
                    resumeTimers()
                }
            }
        }

    init {
        setBackgroundColor(Color.WHITE)
        setLayerType(View.LAYER_TYPE_HARDWARE, null)
        setInitialScale(0)
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            loadsImagesAutomatically = true
            javaScriptCanOpenWindowsAutomatically = true
            mediaPlaybackRequiresUserGesture = false
            builtInZoomControls = true
            displayZoomControls = false
            setSupportZoom(true)
            useWideViewPort = true
            loadWithOverviewMode = true
            allowFileAccess = false
            allowContentAccess = false
            cacheMode = WebSettings.LOAD_DEFAULT
            setSupportMultipleWindows(true)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            offscreenPreRaster = true
            textZoom = 100
        }
        runCatching {
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(this, true)
        }
        setDownloadListener { _, _, _, _, _ -> }
        applyThemeDarkeningStrategy(isDark = false)
    }

    fun applyThemeDarkeningStrategy(isDark: Boolean) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                settings.isAlgorithmicDarkeningAllowed = false
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK_STRATEGY)) {
                @Suppress("DEPRECATION")
                WebSettingsCompat.setForceDarkStrategy(
                    settings,
                    WebSettingsCompat.DARK_STRATEGY_WEB_THEME_DARKENING_ONLY,
                )
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
                @Suppress("DEPRECATION")
                WebSettingsCompat.setForceDark(
                    settings,
                    if (isDark) WebSettingsCompat.FORCE_DARK_ON else WebSettingsCompat.FORCE_DARK_OFF,
                )
            }
        }
    }

    internal var lastEffectiveWindowVisibility: Int = View.VISIBLE
        private set

    internal fun dispatchWindowVisibilityForTest(visibility: Int) {
        onWindowVisibilityChanged(visibility)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        val effective = if (keepAliveActive) View.VISIBLE else visibility
        lastEffectiveWindowVisibility = effective
        super.onWindowVisibilityChanged(effective)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        val effective = if (keepAliveActive) View.VISIBLE else visibility
        super.onVisibilityChanged(changedView, effective)
    }
}
