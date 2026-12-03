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
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import com.trimail.domain.model.AppSettings
import com.trimail.domain.model.AutoCleanSettings
import com.trimail.domain.model.CleanAction
import com.trimail.domain.model.CleanupCategory
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.trimail.domain.model.ImageMode
import com.trimail.domain.model.NotifyMode
import com.trimail.domain.model.SwipeAction
import com.trimail.domain.model.ThemeMode
import com.trimail.domain.repository.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.sync.withLock
import com.trimail.data.repository.MailStateLock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SettingsRepositoryImpl @Inject constructor(
    private val store: DataStore<Preferences>,
    private val stateLock: MailStateLock,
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
        val notifyMode = stringPreferencesKey("notify_mode")
        val acOn = booleanPreferencesKey("ac_enabled")
        val acPromo = intPreferencesKey("ac_promo_days")
        val acReceipt = intPreferencesKey("ac_receipt_days")
        val acBill = intPreferencesKey("ac_bill_days")
        val acRead = booleanPreferencesKey("ac_only_read")
        val acAction = stringPreferencesKey("ac_promo_action")
        val acLast = longPreferencesKey("ac_last_run")
        val acExtra = stringPreferencesKey("ac_expanded_days")
        val acAccounts = stringPreferencesKey("ac_account_days")
    }

    private val defaults = AppSettings()

    private fun decodeDays(raw: Map<String, Int>): Map<CleanupCategory, Int> =
        raw.mapNotNull { (name, days) ->
            runCatching { CleanupCategory.valueOf(name) }.getOrNull()?.let { it to days.coerceIn(0, 3650) }
        }.toMap()
    private fun encodeDays(rules: Map<CleanupCategory, Int>) = rules.mapKeys { it.key.name }


    override val settings: Flow<AppSettings> = store.data.map { p ->
        AppSettings(
            themeMode = p[K.theme]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: defaults.themeMode,
            dynamicColor = p[K.dynamic] ?: defaults.dynamicColor,
            waitingOnDays = p[K.waitDays] ?: defaults.waitingOnDays,
            swipeLeft = p[K.swipeL]?.let { runCatching { SwipeAction.valueOf(it) }.getOrNull() } ?: defaults.swipeLeft,
            swipeRight = p[K.swipeR]?.let { runCatching { SwipeAction.valueOf(it) }.getOrNull() } ?: defaults.swipeRight,
            imageMode = p[K.imageMode]?.let { runCatching { ImageMode.valueOf(it) }.getOrNull() } ?: defaults.imageMode,
            imapIdle = p[K.idle] ?: defaults.imapIdle,
            // Older versions only had an on/off switch; "off" carries over.
            notifyMode = p[K.notifyMode]?.let { runCatching { NotifyMode.valueOf(it) }.getOrNull() }
                ?: if (p[K.notif] == false) NotifyMode.OFF else defaults.notifyMode,
            autoClean = AutoCleanSettings(
                enabled = p[K.acOn] ?: false,
                promoDays = p[K.acPromo] ?: 7,
                receiptDays = p[K.acReceipt] ?: 30,
                billDays = p[K.acBill] ?: 0,
                onlyRead = p[K.acRead] ?: true,
                promoAction = p[K.acAction]?.let { runCatching { CleanAction.valueOf(it) }.getOrNull() } ?: CleanAction.ARCHIVE,
                // Never silently enroll existing Auto-Clean users into new categories.
                extraDays = p[K.acExtra]?.let { stored ->
                    runCatching { decodeDays(Json.decodeFromString<Map<String, Int>>(stored)) }.getOrNull()
                } ?: if (p[K.acOn] != null || p[K.acPromo] != null)
                    CleanupCategory.extraDefaults.mapValues { 0 } else CleanupCategory.extraDefaults,
                accountDays = p[K.acAccounts]?.let { stored ->
                    runCatching {
                        Json.decodeFromString<Map<String, Map<String, Int>>>(stored).mapValues { decodeDays(it.value) }
                    }.getOrNull()
                }.orEmpty(),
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
    override suspend fun setNotifyMode(mode: NotifyMode) { store.edit { it[K.notifyMode] = mode.name } }
    override suspend fun setAutoClean(settings: AutoCleanSettings) = stateLock.mutex.withLock {
        store.edit {
            it[K.acOn] = settings.enabled
            it[K.acPromo] = settings.promoDays
            it[K.acReceipt] = settings.receiptDays
            it[K.acBill] = settings.billDays
            it[K.acRead] = settings.onlyRead
            it[K.acAction] = settings.promoAction.name
            it[K.acExtra] = Json.encodeToString(encodeDays(settings.extraDays))
            it[K.acAccounts] = Json.encodeToString(settings.accountDays.mapValues { encodeDays(it.value) })
        }
        Unit
    }
    override suspend fun setLastAutoClean(millis: Long) { store.edit { it[K.acLast] = millis } }
}

/**
 * Yahoo app passwords, encrypted with an AES-256-GCM key that lives in the Android Keystore
 * (the key never leaves secure hardware). Replaces the deprecated androidx.security-crypto
 * EncryptedSharedPreferences; anything stored there by older versions is migrated on first read.
 */
@Singleton
class SecureStore @Inject constructor(@ApplicationContext private val context: Context) {

    private companion object {
        const val KEY_ALIAS = "trimail_secrets_v2"
        const val PREFS = "trimail_secure_v2"
        const val TRANSFORM = "AES/GCM/NoPadding"
    }

    private val prefs: SharedPreferences by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val out = cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String? = runCatching {
        val bytes = Base64.decode(stored, Base64.NO_WRAP)
        val iv = bytes.copyOfRange(0, 12)
        val cipher = Cipher.getInstance(TRANSFORM).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
        String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
    }.getOrNull()

    fun putPassword(accountId: String, password: String) {
        prefs.edit().putString("pw_$accountId", encrypt(password)).apply()
    }

    fun password(accountId: String): String? {
        prefs.getString("pw_$accountId", null)?.let { return decrypt(it) }
        return migrateLegacy(accountId)
    }

    fun remove(accountId: String) {
        prefs.edit().remove("pw_$accountId").apply()
        runCatching { legacy()?.edit()?.remove("pw_$accountId")?.apply() }
    }

    /** Reads a password saved by v1.0.x (EncryptedSharedPreferences), re-saves it in the new store, deletes the old copy. */
    @Suppress("DEPRECATION")
    private fun migrateLegacy(accountId: String): String? {
        val old = runCatching { legacy() }.getOrNull() ?: return null
        val pw = old.getString("pw_$accountId", null) ?: return null
        putPassword(accountId, pw)
        old.edit().remove("pw_$accountId").apply()
        return pw
    }

    @Suppress("DEPRECATION")
    private fun legacy(): SharedPreferences? {
        if (!java.io.File(context.applicationInfo.dataDir, "shared_prefs/trimail_secure.xml").exists()) return null
        val mk = androidx.security.crypto.MasterKey.Builder(context)
            .setKeyScheme(androidx.security.crypto.MasterKey.KeyScheme.AES256_GCM).build()
        return androidx.security.crypto.EncryptedSharedPreferences.create(
            context, "trimail_secure", mk,
            androidx.security.crypto.EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            androidx.security.crypto.EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }
}
