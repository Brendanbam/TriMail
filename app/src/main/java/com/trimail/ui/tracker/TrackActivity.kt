package com.trimail.ui.tracker

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.trimail.domain.model.AppSettings
import com.trimail.domain.repository.SettingsRepository
import com.trimail.ui.components.DeckIconButton
import com.trimail.ui.components.DeckTopBar
import com.trimail.ui.theme.Deck
import com.trimail.ui.theme.TriMailTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Live carrier tracking inside TriMail: the carrier's own tracking page (every scan and location),
 * without leaving the app. Only opened by TriMail itself with a carrier URL it built.
 */
@AndroidEntryPoint
class TrackActivity : ComponentActivity() {

    @Inject lateinit var settings: SettingsRepository

    companion object {
        private const val EXTRA_URL = "url"
        private const val EXTRA_TITLE = "title"

        fun open(context: Context, url: String, title: String) {
            context.startActivity(
                Intent(context, TrackActivity::class.java).putExtra(EXTRA_URL, url).putExtra(EXTRA_TITLE, title)
                    .apply { if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            )
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL)?.takeIf { it.startsWith("https://") } ?: run { finish(); return }
        val title = intent.getStringExtra(EXTRA_TITLE) ?: "Tracking"

        setContent {
            val s by settings.settings.collectAsState(AppSettings())
            TriMailTheme(s) {
                var loading by remember { mutableStateOf(true) }
                var web by remember { mutableStateOf<WebView?>(null) }
                BackHandler {
                    val w = web
                    if (w != null && w.canGoBack()) w.goBack() else finish()
                }
                Column(Modifier.fillMaxSize().background(Deck.colors.background)) {
                    DeckTopBar(title, onBack = { finish() }) {
                        DeckIconButton(Icons.Default.Refresh, "Reload", { web?.reload() })
                        DeckIconButton(Icons.AutoMirrored.Filled.OpenInNew, "Open in browser", {
                            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(web?.url ?: url))) }
                        })
                    }
                    Box(Modifier.fillMaxWidth()) {
                        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    AndroidView(
                        modifier = Modifier.fillMaxSize().navigationBarsPadding(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                // Carrier tracking pages are web apps: they need JavaScript and storage.
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.allowFileAccess = false
                                settings.allowContentAccess = false
                                settings.loadWithOverviewMode = true
                                settings.useWideViewPort = true
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                        val scheme = request.url.scheme?.lowercase()
                                        if (scheme == "https" || scheme == "http") return false
                                        // tel:, mailto:, app links etc. go to the right app; intent: and file: are ignored.
                                        if (scheme == "tel" || scheme == "mailto") runCatching { startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                                        return true
                                    }
                                    override fun onPageStarted(view: WebView, u: String?, favicon: Bitmap?) { loading = true }
                                    override fun onPageFinished(view: WebView, u: String?) { loading = false }
                                }
                                loadUrl(url)
                                web = this
                            }
                        },
                    )
                }
            }
        }
    }
}
