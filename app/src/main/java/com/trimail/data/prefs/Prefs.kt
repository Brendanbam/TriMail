package com.trimail.data.prefs

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.trimail.domain.model.AppSettings
import com.trimail.domain.model.AutoCleanSettings
import com.trimail.domain.model.CleanAction
import com.trimail.domain.model.ImageMode
import com.trimail.domain.model.SwipeAction
import com.trimail.domain.model.ThemeMode
import com.trimail.domain.repository.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SettingsRepositoryImpl @Inject constructor(
    private val store: DataStore<Preferences>,
) : SettingsRepository {

    private object K {
        val theme = stringPreferencesKey("theme")
        val dynamic = booleanPreferencesKey("dynamic")
        val waitDays = intPreferencesKey("wait_days")
        val swipeL = stringPreferencesKey("swipe_left")
        val swipeR = stringPreferencesKey("swipe_right")
        val imageMode = stringPreferencesKey("image_mode")
        val idle = booleanPreferencesKey("imap_idle")
        val notif = booleanPreferencesKey("notifications")
        val acOn = booleanPreferencesKey("ac_enabled")
        val acPromo = intPreferencesKey("ac_promo_days")
        val acReceipt = intPreferencesKey("ac_receipt_days")
        val acBill = intPreferencesKey("ac_bill_days")
        val acRead = booleanPreferencesKey("ac_only_read")
        val acAction = stringPreferencesKey("ac_promo_action")
        val acLast = longPreferencesKey("ac_last_run")
    }

    private val defaults = AppSettings()

    override val settings: Flow<AppSettings> = store.data.map { p ->
        AppSettings(
            themeMode = p[K.theme]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: defaults.themeMode,
            dynamicColor = p[K.dynamic] ?: defaults.dynamicColor,
            waitingOnDays = p[K.waitDays] ?: defaults.waitingOnDays,
            swipeLeft = p[K.swipeL]?.let { runCatching { SwipeAction.valueOf(it) }.getOrNull() } ?: defaults.swipeLeft,
            swipeRight = p[K.swipeR]?.let { runCatching { SwipeAction.valueOf(it) }.getOrNull() } ?: defaults.swipeRight,
            imageMode = p[K.imageMode]?.let { runCatching { ImageMode.valueOf(it) }.getOrNull() } ?: defaults.imageMode,
            imapIdle = p[K.idle] ?: defaults.imapIdle,
            notifications = p[K.notif] ?: defaults.notifications,
            autoClean = AutoCleanSettings(
                enabled = p[K.acOn] ?: false,
                promoDays = p[K.acPromo] ?: 7,
                receiptDays = p[K.acReceipt] ?: 30,
                billDays = p[K.acBill] ?: 0,
                onlyRead = p[K.acRead] ?: true,
                promoAction = p[K.acAction]?.let { runCatching { CleanAction.valueOf(it) }.getOrNull() } ?: CleanAction.ARCHIVE,
            ),
            lastAutoClean = p[K.acLast] ?: 0L,
        )
    }

    override suspend fun current(): AppSettings = settings.first()
    override suspend fun setThemeMode(mode: ThemeMode) { store.edit { it[K.theme] = mode.name } }
    override suspend fun setDynamicColor(enabled: Boolean) { store.edit { it[K.dynamic] = enabled } }
    override suspend fun setWaitingOnDays(days: Int) { store.edit { it[K.waitDays] = days } }
    override suspend fun setSwipeLeft(action: SwipeAction) { store.edit { it[K.swipeL] = action.name } }
    override suspend fun setSwipeRight(action: SwipeAction) { store.edit { it[K.swipeR] = action.name } }
    override suspend fun setImageMode(mode: ImageMode) { store.edit { it[K.imageMode] = mode.name } }
    override suspend fun setImapIdle(enabled: Boolean) { store.edit { it[K.idle] = enabled } }
    override suspend fun setNotifications(enabled: Boolean) { store.edit { it[K.notif] = enabled } }
    override suspend fun setAutoClean(settings: AutoCleanSettings) {
        store.edit {
            it[K.acOn] = settings.enabled
            it[K.acPromo] = settings.promoDays
            it[K.acReceipt] = settings.receiptDays
            it[K.acBill] = settings.billDays
            it[K.acRead] = settings.onlyRead
            it[K.acAction] = settings.promoAction.name
        }
    }
    override suspend fun setLastAutoClean(millis: Long) { store.edit { it[K.acLast] = millis } }
}

/** Yahoo app passwords live in EncryptedSharedPreferences backed by an Android Keystore master key. */
@Singleton
class SecureStore @Inject constructor(@ApplicationContext context: Context) {
    private val prefs: SharedPreferences by lazy {
        val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            context,
            "trimail_secure",
            key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    fun putPassword(accountId: String, password: String) {
        prefs.edit().putString("pw_$accountId", password).apply()
    }

    fun password(accountId: String): String? = prefs.getString("pw_$accountId", null)

    fun remove(accountId: String) {
        prefs.edit().remove("pw_$accountId").apply()
    }
}
