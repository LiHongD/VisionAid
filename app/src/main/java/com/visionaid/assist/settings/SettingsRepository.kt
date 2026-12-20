package com.visionaid.assist.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "visionaid_settings")

/**
 * 设置本地持久化（Jetpack DataStore，纯本地文件，无网络同步）。
 * 重点：语速、提醒距离阈值、震动强度、常用联系人、静音状态均落盘，重启后自动恢复。
 */
class SettingsRepository(context: Context) {

    private val dataStore = context.applicationContext.settingsDataStore

    val settings: Flow<AppSettings> = dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { it.toAppSettings() }

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        dataStore.edit { prefs ->
            val updated = transform(prefs.toAppSettings())
            prefs.write(updated)
        }
    }

    private fun Preferences.toAppSettings(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            disclaimerAccepted = this[KEY_DISCLAIMER] ?: d.disclaimerAccepted,
            speechRate = (this[KEY_SPEECH_RATE] ?: d.speechRate).coerceIn(0.6f, 1.8f),
            speechVolume = (this[KEY_SPEECH_VOLUME] ?: d.speechVolume).coerceIn(0.3f, 1f),
            hapticIntensity = (this[KEY_HAPTIC_INTENSITY] ?: d.hapticIntensity).coerceIn(0.2f, 1f),
            reminderRangeMeters = (this[KEY_REMINDER_RANGE] ?: d.reminderRangeMeters).coerceIn(1.5f, 4f),
            muted = this[KEY_MUTED] ?: d.muted,
            demoViewEnabled = this[KEY_DEMO_VIEW] ?: d.demoViewEnabled,
            simulateEmergency = this[KEY_SIMULATE_EMERGENCY] ?: d.simulateEmergency,
            contacts = ContactCodec.decode(this[KEY_CONTACTS]) ?: d.contacts,
        )
    }

    private fun androidx.datastore.preferences.core.MutablePreferences.write(s: AppSettings) {
        this[KEY_DISCLAIMER] = s.disclaimerAccepted
        this[KEY_SPEECH_RATE] = s.speechRate
        this[KEY_SPEECH_VOLUME] = s.speechVolume
        this[KEY_HAPTIC_INTENSITY] = s.hapticIntensity
        this[KEY_REMINDER_RANGE] = s.reminderRangeMeters
        this[KEY_MUTED] = s.muted
        this[KEY_DEMO_VIEW] = s.demoViewEnabled
        this[KEY_SIMULATE_EMERGENCY] = s.simulateEmergency
        this[KEY_CONTACTS] = ContactCodec.encode(s.contacts)
    }

    companion object {
        private val KEY_DISCLAIMER = booleanPreferencesKey("disclaimer_accepted")
        private val KEY_SPEECH_RATE = floatPreferencesKey("speech_rate")
        private val KEY_SPEECH_VOLUME = floatPreferencesKey("speech_volume")
        private val KEY_HAPTIC_INTENSITY = floatPreferencesKey("haptic_intensity")
        private val KEY_REMINDER_RANGE = floatPreferencesKey("reminder_range_m")
        private val KEY_MUTED = booleanPreferencesKey("muted")
        private val KEY_DEMO_VIEW = booleanPreferencesKey("demo_view")
        private val KEY_SIMULATE_EMERGENCY = booleanPreferencesKey("simulate_emergency")
        private val KEY_CONTACTS = stringPreferencesKey("contacts")
    }
}