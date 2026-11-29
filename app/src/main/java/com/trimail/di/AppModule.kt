package com.trimail.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import com.trimail.data.local.TriMailDatabase
import com.trimail.data.prefs.SettingsRepositoryImpl
import com.trimail.data.repository.AccountRepositoryImpl
import com.trimail.data.repository.MailRepositoryImpl
import com.trimail.data.repository.RulesRepositoryImpl
import com.trimail.domain.repository.AccountRepository
import com.trimail.domain.repository.MailRepository
import com.trimail.domain.repository.RulesRepository
import com.trimail.domain.repository.SettingsRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides @Singleton
    fun database(@ApplicationContext context: Context): TriMailDatabase =
        Room.databaseBuilder(context, TriMailDatabase::class.java, "trimail.db")
            // Real migrations keep accounts and mail across updates. Only a downgrade (installing an
            // older APK over a newer one) may rebuild the database.
            .addMigrations(*TriMailDatabase.ALL_MIGRATIONS)
            .fallbackToDestructiveMigrationOnDowngrade()
            .build()

    @Provides @Singleton
    fun okHttp(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    @Provides @Singleton
    fun json(): Json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Provides @Singleton
    fun dataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create { context.preferencesDataStoreFile("settings") }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class BindingsModule {
    @Binds abstract fun mail(impl: MailRepositoryImpl): MailRepository
    @Binds abstract fun accounts(impl: AccountRepositoryImpl): AccountRepository
    @Binds abstract fun rules(impl: RulesRepositoryImpl): RulesRepository
    @Binds abstract fun settings(impl: SettingsRepositoryImpl): SettingsRepository
}
