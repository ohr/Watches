package org.ear.watches.data.repository

import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.ear.watches.data.model.AppAutoSortOption
import org.ear.watches.data.model.AppFontSize
import org.ear.watches.data.model.AppLanguage
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.data.model.AppSettings
import org.ear.watches.data.model.AppThemeMode
import java.io.IOException
import java.util.UUID

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "app_settings",
    produceMigrations = { listOf(SettingsLegacyMigration) }
)

/**
 * Repository for persisting user preferences.
 *
 * All settings are stored as a single JSON-encoded [AppSettings] under [APP_SETTINGS_JSON].
 * Individual keys written by older app versions are folded into that JSON exactly once by
 * [SettingsLegacyMigration] and then removed.
 */
class SettingsRepository(
    private val dataStore: DataStore<Preferences>
) {
    constructor(context: Context) : this(context.applicationContext.settingsDataStore)

    val settingsFlow: Flow<AppSettings> = dataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map(::decodeSettings)

    private suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
        dataStore.edit { preferences ->
            preferences[APP_SETTINGS_JSON] = json.encodeToString(transform(decodeSettings(preferences)))
        }
    }

    suspend fun saveSettings(settings: AppSettings) {
        dataStore.edit { it[APP_SETTINGS_JSON] = json.encodeToString(settings) }
    }

    suspend fun setSoundEnabled(enabled: Boolean) = updateSettings { it.copy(soundEnabled = enabled) }

    suspend fun setHapticsEnabled(enabled: Boolean) = updateSettings { it.copy(hapticsEnabled = enabled) }

    suspend fun setHardwareKeysEnabled(enabled: Boolean) =
        updateSettings { it.copy(hardwareVolumeKeysEnabled = enabled) }

    suspend fun setRunningDisplayPrecision(precision: AppPrecision) =
        updateSettings { it.copy(runningDisplayPrecision = precision) }

    suspend fun setTimePrecision(precision: AppPrecision) = updateSettings { it.copy(timePrecision = precision) }

    suspend fun setAutoSortOption(option: AppAutoSortOption) = updateSettings { it.copy(autoSortOption = option) }

    suspend fun setKeepScreenOnWhileRunning(enabled: Boolean) =
        updateSettings { it.copy(keepScreenOnWhileRunning = enabled) }

    suspend fun setShowRunningNotification(enabled: Boolean) =
        updateSettings { it.copy(showRunningNotification = enabled) }

    suspend fun setProminentRunningNotification(enabled: Boolean) =
        updateSettings { it.copy(prominentRunningNotification = enabled) }

    suspend fun setDiagnosticLogEnabled(enabled: Boolean) =
        updateSettings { it.copy(diagnosticLogEnabled = enabled) }

    suspend fun setStationName(name: String) = updateSettings { it.copy(stationName = name.trim()) }

    suspend fun setSharedWatchesEnabled(enabled: Boolean) =
        updateSettings { it.copy(sharedWatchesEnabled = enabled) }

    suspend fun setUseDynamicColor(enabled: Boolean) = updateSettings { it.copy(useDynamicColor = enabled) }

    suspend fun resetSettingsToDefault() = saveSettings(AppSettings())

    /**
     * Stable random ID of this installation, used to identify the device in shared sessions.
     * Stored outside [AppSettings], so resetting the settings keeps it.
     */
    suspend fun deviceId(): String {
        dataStore.data.first()[DEVICE_ID]?.let { return it }
        var id = ""
        dataStore.edit { preferences ->
            id = preferences[DEVICE_ID] ?: UUID.randomUUID().toString().also { preferences[DEVICE_ID] = it }
        }
        return id
    }

    suspend fun setAppLanguage(language: AppLanguage) = updateSettings { it.copy(language = language) }

    suspend fun setThemeMode(themeMode: AppThemeMode) =
        updateSettings { it.copy(themeMode = themeMode) }

    suspend fun setFontSizeScale(fontSizeScale: AppFontSize) =
        updateSettings { it.copy(fontSizeScale = fontSizeScale) }

    suspend fun addProposedAthleteName(name: String) {
        val trimmed = name.trim()
        if (trimmed.isBlank()) return
        updateSettings { current ->
            if (trimmed in current.proposedAthleteNames) current
            else current.copy(proposedAthleteNames = current.proposedAthleteNames + trimmed)
        }
    }

    suspend fun removeProposedAthleteName(name: String) =
        updateSettings { it.copy(proposedAthleteNames = it.proposedAthleteNames - name) }

    suspend fun addProposedRunName(name: String) {
        val trimmed = name.trim()
        if (trimmed.isBlank()) return
        updateSettings { current ->
            if (trimmed in current.proposedRunNames) current
            else current.copy(proposedRunNames = current.proposedRunNames + trimmed)
        }
    }

    suspend fun removeProposedRunName(name: String) =
        updateSettings { it.copy(proposedRunNames = it.proposedRunNames - name) }

    companion object {
        val APP_SETTINGS_JSON = stringPreferencesKey("app_settings_json")
        val DEVICE_ID = stringPreferencesKey("device_id")

        internal val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        /** Decodes the stored settings; missing or unreadable data yields the defaults. */
        internal fun decodeSettings(preferences: Preferences): AppSettings =
            preferences[APP_SETTINGS_JSON]
                ?.let { runCatching { json.decodeFromString<AppSettings>(it) }.getOrNull() }
                ?: AppSettings()
    }
}

/**
 * One-time migration from the individual preference keys used by older app versions to the
 * single JSON blob. Runs before the first read whenever any legacy key is still present.
 */
object SettingsLegacyMigration : DataMigration<Preferences> {

    val SOUND_ENABLED = booleanPreferencesKey("sound_enabled")
    val HAPTICS_ENABLED = booleanPreferencesKey("haptics_enabled")
    val LEGACY_SOUND_HAPTICS_ENABLED = booleanPreferencesKey("sound_haptics_enabled")
    val HARDWARE_KEYS_ENABLED = booleanPreferencesKey("hardware_keys_enabled")
    val RUNNING_DISPLAY_PRECISION = stringPreferencesKey("running_display_precision")
    val TIME_PRECISION = stringPreferencesKey("time_precision")
    val AUTO_SORT_OPTION = stringPreferencesKey("auto_sort_option")
    val AUTO_SORT_ENABLED = booleanPreferencesKey("auto_sort_enabled")
    val APP_LANGUAGE = stringPreferencesKey("app_language")
    val KEEP_SCREEN_ON_WHILE_RUNNING = booleanPreferencesKey("keep_screen_on_while_running")
    val USE_DYNAMIC_COLOR = booleanPreferencesKey("use_dynamic_color")

    private val LEGACY_KEYS: List<Preferences.Key<*>> = listOf(
        SOUND_ENABLED, HAPTICS_ENABLED, LEGACY_SOUND_HAPTICS_ENABLED, HARDWARE_KEYS_ENABLED,
        RUNNING_DISPLAY_PRECISION, TIME_PRECISION, AUTO_SORT_OPTION, AUTO_SORT_ENABLED,
        APP_LANGUAGE, KEEP_SCREEN_ON_WHILE_RUNNING, USE_DYNAMIC_COLOR
    )

    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        LEGACY_KEYS.any { currentData.contains(it) }

    override suspend fun migrate(currentData: Preferences): Preferences {
        val settings = mergeLegacySettings(currentData)
        return currentData.toMutablePreferences().apply {
            LEGACY_KEYS.forEach { remove(it) }
            this[SettingsRepository.APP_SETTINGS_JSON] = SettingsRepository.json.encodeToString(settings)
        }.toPreferences()
    }

    override suspend fun cleanUp() = Unit

    /**
     * Combines the JSON blob (if any) with legacy keys. Fields present in the JSON win; fields that
     * older JSON versions did not contain are taken from the legacy keys.
     */
    internal fun mergeLegacySettings(preferences: Preferences): AppSettings {
        val jsonObject = settingsJson(preferences)
        val decoded = jsonObject?.let(::decodeSettings) ?: return fromLegacyKeys(preferences)
        val legacySoundHaptics = preferences[LEGACY_SOUND_HAPTICS_ENABLED]

        /** The JSON value if the JSON has [field], else the legacy value (if there is one). */
        fun <T> jsonOrLegacy(field: String, fromJson: T, legacy: T?): T {
            if (jsonObject.containsKey(field)) {
                return fromJson
            }
            return legacy ?: fromJson
        }

        return decoded.copy(
            soundEnabled = jsonOrLegacy(
                "soundEnabled", decoded.soundEnabled, preferences[SOUND_ENABLED] ?: legacySoundHaptics
            ),
            hapticsEnabled = jsonOrLegacy(
                "hapticsEnabled", decoded.hapticsEnabled, preferences[HAPTICS_ENABLED] ?: legacySoundHaptics
            ),
            keepScreenOnWhileRunning = jsonOrLegacy(
                "keepScreenOnWhileRunning", decoded.keepScreenOnWhileRunning, preferences[KEEP_SCREEN_ON_WHILE_RUNNING]
            ),
            useDynamicColor = jsonOrLegacy("useDynamicColor", decoded.useDynamicColor, preferences[USE_DYNAMIC_COLOR]),
            autoSortOption = mergedAutoSortOption(jsonObject, decoded, preferences)
        )
    }

    private fun settingsJson(preferences: Preferences): JsonObject? {
        val text = preferences[SettingsRepository.APP_SETTINGS_JSON] ?: return null
        return runCatching { SettingsRepository.json.parseToJsonElement(text).jsonObject }.getOrNull()
    }

    private fun decodeSettings(jsonObject: JsonObject): AppSettings? =
        runCatching { SettingsRepository.json.decodeFromJsonElement(AppSettings.serializer(), jsonObject) }.getOrNull()

    /** Auto sort: the JSON's option, else its older "autoSortEnabled" flag, else the legacy key. */
    private fun mergedAutoSortOption(jsonObject: JsonObject, decoded: AppSettings, preferences: Preferences): AppAutoSortOption =
        when {
            jsonObject.containsKey("autoSortOption") -> decoded.autoSortOption
            jsonObject.booleanField("autoSortEnabled") == true -> AppAutoSortOption.BY_FASTEST_LAP
            else -> legacyAutoSortOption(preferences) ?: decoded.autoSortOption
        }

    private fun fromLegacyKeys(preferences: Preferences): AppSettings {
        val defaults = AppSettings()
        val legacySoundHaptics = preferences[LEGACY_SOUND_HAPTICS_ENABLED]
        return defaults.copy(
            soundEnabled = preferences[SOUND_ENABLED] ?: legacySoundHaptics ?: defaults.soundEnabled,
            hapticsEnabled = preferences[HAPTICS_ENABLED] ?: legacySoundHaptics ?: defaults.hapticsEnabled,
            hardwareVolumeKeysEnabled = preferences[HARDWARE_KEYS_ENABLED] ?: defaults.hardwareVolumeKeysEnabled,
            runningDisplayPrecision = preferences[RUNNING_DISPLAY_PRECISION].toPrecision() ?: defaults.runningDisplayPrecision,
            timePrecision = preferences[TIME_PRECISION].toPrecision() ?: defaults.timePrecision,
            autoSortOption = legacyAutoSortOption(preferences) ?: defaults.autoSortOption,
            language = AppLanguage.fromName(preferences[APP_LANGUAGE]) ?: defaults.language,
            keepScreenOnWhileRunning = preferences[KEEP_SCREEN_ON_WHILE_RUNNING] ?: defaults.keepScreenOnWhileRunning,
            useDynamicColor = preferences[USE_DYNAMIC_COLOR] ?: defaults.useDynamicColor
        )
    }

    private fun legacyAutoSortOption(preferences: Preferences): AppAutoSortOption? {
        val option = preferences[AUTO_SORT_OPTION]
        if (option != null) {
            return AppAutoSortOption.fromStored(option)
        }
        return when (preferences[AUTO_SORT_ENABLED]) {
            true -> AppAutoSortOption.BY_FASTEST_LAP
            false -> AppAutoSortOption.NONE
            null -> null
        }
    }

    private fun String?.toPrecision(): AppPrecision? = AppPrecision.fromName(this)

    private fun JsonObject.booleanField(name: String): Boolean? =
        runCatching { this[name]?.jsonPrimitive?.booleanOrNull }.getOrNull()
}
