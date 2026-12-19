package com.ai.lgpt.me.data.repository

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.ai.lgpt.me.data.model.AppSettings
import com.ai.lgpt.me.data.model.AppThemeMode
import com.ai.lgpt.me.data.model.ModelFormat
import com.ai.lgpt.me.data.model.ModelSettings
import com.ai.lgpt.me.data.model.StorageMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "lgpt_settings")

class SettingsRepository(private val context: Context) {

    private object Keys {
        val MODEL_URI = stringPreferencesKey("model_uri")
        val MODEL_NAME = stringPreferencesKey("model_name")
        val MODEL_LOCAL_PATH = stringPreferencesKey("model_local_path")
        val MODEL_FORMAT = stringPreferencesKey("model_format")
        val STORAGE_MODE = stringPreferencesKey("storage_mode")
        val CONTEXT_LENGTH = intPreferencesKey("context_length")
        val THREADS = intPreferencesKey("threads")
        val TEMPERATURE = floatPreferencesKey("temperature")
        val TOP_P = floatPreferencesKey("top_p")
        val REPEAT_PENALTY = floatPreferencesKey("repeat_penalty")
        val SOFT_THRESHOLD = floatPreferencesKey("soft_compaction_threshold")
        val CRITICAL_THRESHOLD = floatPreferencesKey("critical_compaction_threshold")
        val ENABLED_TOOLS = stringSetPreferencesKey("enabled_tools")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val SHOW_CONTEXT_METER = booleanPreferencesKey("show_context_meter")
        val SHOW_COMPACTION_NOTIFS = booleanPreferencesKey("show_compaction_notifications")
    }

    val settingsFlow: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        AppSettings(
            modelSettings = ModelSettings(
                modelUri = prefs[Keys.MODEL_URI] ?: "",
                modelDisplayName = prefs[Keys.MODEL_NAME] ?: "لم يتم اختيار نموذج",
                resolvedLocalPath = prefs[Keys.MODEL_LOCAL_PATH] ?: "",
                modelFormat = prefs[Keys.MODEL_FORMAT]?.let { runCatching { ModelFormat.valueOf(it) }.getOrNull() }
                    ?: ModelFormat.UNKNOWN,
                storageMode = prefs[Keys.STORAGE_MODE]?.let { runCatching { StorageMode.valueOf(it) }.getOrNull() }
                    ?: StorageMode.AUTO,
                contextLength = prefs[Keys.CONTEXT_LENGTH] ?: 4096,
                threads = prefs[Keys.THREADS] ?: 4,
                temperature = prefs[Keys.TEMPERATURE] ?: 0.7f,
                topP = prefs[Keys.TOP_P] ?: 0.9f,
                repeatPenalty = prefs[Keys.REPEAT_PENALTY] ?: 1.1f,
                softCompactionThreshold = prefs[Keys.SOFT_THRESHOLD] ?: 0.70f,
                criticalCompactionThreshold = prefs[Keys.CRITICAL_THRESHOLD] ?: 0.98f,
                enabledTools = prefs[Keys.ENABLED_TOOLS] ?: setOf("rag_search", "local_calculator", "local_clock")
            ),
            themeMode = prefs[Keys.THEME_MODE]?.let { runCatching { AppThemeMode.valueOf(it) }.getOrNull() }
                ?: AppThemeMode.DARK,
            showContextMeter = prefs[Keys.SHOW_CONTEXT_METER] ?: true,
            showCompactionNotifications = prefs[Keys.SHOW_COMPACTION_NOTIFS] ?: true
        )
    }

    suspend fun updateSettings(update: AppSettings) {
        context.dataStore.edit { prefs ->
            val m = update.modelSettings
            prefs[Keys.MODEL_URI] = m.modelUri
            prefs[Keys.MODEL_NAME] = m.modelDisplayName
            prefs[Keys.MODEL_LOCAL_PATH] = m.resolvedLocalPath
            prefs[Keys.MODEL_FORMAT] = m.modelFormat.name
            prefs[Keys.STORAGE_MODE] = m.storageMode.name
            prefs[Keys.CONTEXT_LENGTH] = m.contextLength
            prefs[Keys.THREADS] = m.threads
            prefs[Keys.TEMPERATURE] = m.temperature
            prefs[Keys.TOP_P] = m.topP
            prefs[Keys.REPEAT_PENALTY] = m.repeatPenalty
            prefs[Keys.SOFT_THRESHOLD] = m.softCompactionThreshold
            prefs[Keys.CRITICAL_THRESHOLD] = m.criticalCompactionThreshold
            prefs[Keys.ENABLED_TOOLS] = m.enabledTools
            prefs[Keys.THEME_MODE] = update.themeMode.name
            prefs[Keys.SHOW_CONTEXT_METER] = update.showContextMeter
            prefs[Keys.SHOW_COMPACTION_NOTIFS] = update.showCompactionNotifications
        }
    }
}
