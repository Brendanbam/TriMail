package com.trimail

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.trimail.domain.model.AppSettings
import com.trimail.domain.repository.SettingsRepository
import com.trimail.sync.NotificationHelper
import com.trimail.ui.accounts.AccountSetupScreen
import com.trimail.ui.clean.AutoCleanScreen
import com.trimail.ui.compose.ComposeScreen
import com.trimail.ui.mailbox.MailboxScreen
import com.trimail.ui.rules.RulesScreen
import com.trimail.ui.settings.SettingsScreen
import com.trimail.ui.theme.TriMailTheme
import com.trimail.ui.theme.Deck
import com.trimail.ui.thread.ThreadScreen
import com.trimail.ui.tracker.TrackerScreen
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import com.trimail.sync.ImapIdleService

@HiltViewModel
class MainViewModel @Inject constructor(settings: SettingsRepository) : ViewModel() {
    val settings = settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
}

object Routes {
    fun mailbox(box: String) = "mailbox/$box"
    fun thread(key: String) = "thread/${Uri.encode(key)}"
    fun compose(mode: String = "NEW", key: String? = null, to: String? = null, subject: String? = null): String {
        val b = StringBuilder("compose?mode=$mode")
        key?.let { b.append("&key=").append(Uri.encode(it)) }
        to?.let { b.append("&to=").append(Uri.encode(it)) }
        subject?.let { b.append("&subject=").append(Uri.encode(it)) }
        return b.toString()
    }
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    companion object {
        const val EXTRA_ROUTE = "route"
        const val ACTION_COMPOSE = "com.trimail.action.COMPOSE"
        private val SAFE_ROUTES = setOf("accounts", "clean", "rules", "settings", "tracker")
    }

    @Inject lateinit var settingsRepo: SettingsRepository
    @Inject lateinit var widgetUpdater: com.trimail.widget.WidgetUpdater

    private var pendingRoute by mutableStateOf<String?>(null)

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 && savedInstanceState == null &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        pendingRoute = routeFrom(intent)

        setContent {
            val vm: MainViewModel = hiltViewModel()
            val settings by vm.settings.collectAsStateWithLifecycle()
            TriMailTheme(settings) {
                // An in-app light/dark override must update system-bar icons, not just Compose surfaces.
                val dark = Deck.colors.isDark
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                }
                val nav = rememberNavController()
                LaunchedEffect(pendingRoute) {
                    pendingRoute?.let { nav.navigate(it); pendingRoute = null }
                }
                NavHost(nav, startDestination = Routes.mailbox("INBOX")) {
                    composable("mailbox/{box}", arguments = listOf(navArgument("box") { type = NavType.StringType })) {
                        MailboxScreen(
                            onOpenThread = { nav.navigate(Routes.thread(it)) },
                            onCompose = { mode, key, to, subj -> nav.navigate(Routes.compose(mode, key, to, subj)) },
                            onNavigate = { route ->
                                nav.navigate(route) {
                                    if (route.startsWith("mailbox/")) popUpTo(Routes.mailbox("INBOX")) { inclusive = route == Routes.mailbox("INBOX") }
                                    launchSingleTop = true
                                }
                            },
                        )
                    }
                    composable("thread/{key}", arguments = listOf(navArgument("key") { type = NavType.StringType })) {
                        ThreadScreen(
                            onBack = { nav.popBackStack() },
                            onCompose = { mode, key, to, subj -> nav.navigate(Routes.compose(mode, key, to, subj)) },
                        )
                    }
                    composable(
                        "compose?mode={mode}&key={key}&to={to}&subject={subject}",
                        arguments = listOf(
                            navArgument("mode") { type = NavType.StringType; defaultValue = "NEW" },
                            navArgument("key") { type = NavType.StringType; nullable = true; defaultValue = null },
                            navArgument("to") { type = NavType.StringType; nullable = true; defaultValue = null },
                            navArgument("subject") { type = NavType.StringType; nullable = true; defaultValue = null },
                        ),
                    ) { ComposeScreen(onDone = { nav.popBackStack() }) }
                    composable("accounts") { AccountSetupScreen(onBack = { nav.popBackStack() }) }
                    composable("clean") { AutoCleanScreen(onBack = { nav.popBackStack() }) }
                    composable("rules") { RulesScreen(onBack = { nav.popBackStack() }) }
                    composable("settings") { SettingsScreen(onBack = { nav.popBackStack() }, onNavigate = { nav.navigate(it) }) }
                    composable("tracker") {
                        TrackerScreen(onBack = { nav.popBackStack() }, onOpenThread = { nav.navigate(Routes.thread(it)) })
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        routeFrom(intent)?.let { pendingRoute = it }
    }

    override fun onStop() {
        super.onStop()
        // Reads/archives done in the app change the counts on the home screen widget.
        widgetUpdater.refresh()
    }

    override fun onResume() {
        super.onResume()
        // Android only allows starting the Yahoo push service while the app is on screen (or at boot).
        lifecycleScope.launch {
            if (settingsRepo.current().imapIdle) runCatching { ImapIdleService.start(this@MainActivity) }
        }
    }

    private fun routeFrom(intent: Intent?): String? {
        intent ?: return null
        // MainActivity is exported, so never trust extras blindly: unknown routes would crash navigation.
        intent.getStringExtra(NotificationHelper.OPEN_KEY)?.takeIf { it.isNotBlank() && it.length < 1000 }?.let { return Routes.thread(it) }
        intent.getStringExtra(EXTRA_ROUTE)?.takeIf { it in SAFE_ROUTES }?.let { return it }
        if (intent.action == ACTION_COMPOSE) return Routes.compose("NEW")
        if (intent.action == Intent.ACTION_SENDTO) {
            val to = intent.data?.schemeSpecificPart?.substringBefore('?')
            return Routes.compose("NEW", to = to)
        }
        return null
    }
}
