package com.scrollloop.zapp.feature.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.zappPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "zapp_preferences"
)

@Singleton
class PreferencesManager @Inject constructor(
    @ApplicationContext private val context: Context
) {

    val themeMode: Flow<String> = context.zappPreferencesDataStore.data.map { prefs ->
        val raw = prefs[KEY_THEME_MODE] ?: THEME_SYSTEM
        if (raw in VALID_THEMES) raw else THEME_SYSTEM
    }

    val biometricLockEnabled: Flow<Boolean> = context.zappPreferencesDataStore.data.map { prefs ->
        prefs[KEY_BIOMETRIC_LOCK_ENABLED] ?: false
    }

    suspend fun setThemeMode(mode: String) {
        val normalized = if (mode in VALID_THEMES) mode else THEME_SYSTEM
        context.zappPreferencesDataStore.edit { prefs ->
            prefs[KEY_THEME_MODE] = normalized
        }
    }

    suspend fun setBiometricLockEnabled(enabled: Boolean) {
        context.zappPreferencesDataStore.edit { prefs ->
            prefs[KEY_BIOMETRIC_LOCK_ENABLED] = enabled
        }
    }

    companion object {
        const val THEME_SYSTEM = "system"
        const val THEME_DARK = "dark"
        const val THEME_LIGHT = "light"
        private val VALID_THEMES = setOf(THEME_SYSTEM, THEME_DARK, THEME_LIGHT)

        private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        private val KEY_BIOMETRIC_LOCK_ENABLED = booleanPreferencesKey("biometric_lock_enabled")
    }
}
