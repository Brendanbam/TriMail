package com.trimail.ui.tracker

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.trimail.domain.model.AppSettings
import com.trimail.domain.repository.SettingsRepository
import com.trimail.ui.components.DeckIconButton
import com.trimail.ui.components.DeckTopBar
import com.trimail.ui.components.PillButton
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
                var failed by remember { mutableStateOf(false) }
                var browserError by remember { mutableStateOf(false) }
                var web by remember { mutableStateOf<WebView?>(null) }
                val goBack: () -> Unit = {
                    val w = web
                    if (w != null && w.canGoBack()) w.goBack() else finish()
                }
                val reload: () -> Unit = {
                    web?.let { w ->
                        failed = false
                        browserError = false
                        loading = true
                        if (w.url.isNullOrBlank()) w.loadUrl(url) else w.reload()
                    }
                }
                val openBrowser: () -> Unit = {
                    browserError = runCatching {
                        val page = web?.url?.takeIf { Uri.parse(it).scheme in setOf("http", "https") } ?: url
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page)))
                    }.isFailure
                }
                BackHandler(onBack = goBack)
                Column(Modifier.fillMaxSize().background(Deck.colors.background)) {
                    DeckTopBar(title, onBack = goBack) {
                        DeckIconButton(Icons.Default.Refresh, "Reload tracking page", reload)
                        DeckIconButton(Icons.AutoMirrored.Filled.OpenInNew, "Open in browser", openBrowser)
                    }
                    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (browserError) Text(
                        "Could not open a separate app for this link.",
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                    Box(Modifier.weight(1f).fillMaxWidth().navigationBarsPadding()) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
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
                                            // External app links are only followed from an explicit tap.
                                            if (request.isForMainFrame && request.hasGesture() && (scheme == "tel" || scheme == "mailto")) {
                                                browserError = runCatching { startActivity(Intent(Intent.ACTION_VIEW, request.url)) }.isFailure
                                            }
                                            return true
                                        }
                                        override fun onPageStarted(view: WebView, u: String?, favicon: Bitmap?) {
                                            failed = false
                                            loading = true
                                        }
                                        override fun onPageFinished(view: WebView, u: String?) { loading = false }
                                        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                            if (request.isForMainFrame) {
                                                loading = false
                                                failed = true
                                            }
                                        }
                                        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                                            if (request.isForMainFrame) {
                                                loading = false
                                                failed = true
                                            }
                                        }
                                    }
                                    loadUrl(url)
                                    web = this
                                }
                            },
                            onReset = null,
                            onRelease = { view ->
                                web = null
                                view.stopLoading()
                                view.destroy()
                            },
                            update = { view -> view.visibility = if (failed) View.INVISIBLE else View.VISIBLE },
                        )
                        if (failed) {
                            Column(
                                Modifier.fillMaxSize().background(Deck.colors.background).padding(24.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text("Could not load tracking page", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text(
                                    "The carrier may be unavailable or require its own sign-in. Try again, or use your browser.",
                                    color = Deck.colors.textMuted, modifier = Modifier.padding(top = 8.dp, bottom = 16.dp),
                                )
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    PillButton("Retry", reload, icon = Icons.Default.Refresh, filled = true)
                                    PillButton("Open in browser", openBrowser, icon = Icons.AutoMirrored.Filled.OpenInNew)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
