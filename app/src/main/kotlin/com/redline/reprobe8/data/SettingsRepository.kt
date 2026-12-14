package com.redline.reprobe8.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.redline.reprobe8.llm.DEFAULT_LLM_BASE_URL
import com.redline.reprobe8.llm.LlmProviderMode
import com.redline.reprobe8.normalizeLlmBaseUrl
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

private val Context.reProbeSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "re_probe_settings",
)

class SettingsRepository(context: Context) {
    private val appContext = context.applicationContext

    val llmBaseUrl: Flow<String> = appContext.reProbeSettingsDataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { preferences ->
            normalizeLlmBaseUrl(preferences[KEY_LLM_BASE_URL] ?: DEFAULT_LLM_BASE_URL)
        }

    val llmProviderMode: Flow<LlmProviderMode> = appContext.reProbeSettingsDataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { preferences ->
            LlmProviderMode.parseStored(preferences[KEY_LLM_PROVIDER_MODE])
        }

    suspend fun setLlmProviderMode(mode: LlmProviderMode) {
        appContext.reProbeSettingsDataStore.edit { preferences ->
            preferences[KEY_LLM_PROVIDER_MODE] = mode.name
        }
    }

    suspend fun setLlmBaseUrl(rawUrl: String) {
        val normalized = normalizeLlmBaseUrl(rawUrl)
        appContext.reProbeSettingsDataStore.edit { preferences ->
            preferences[KEY_LLM_BASE_URL] = normalized
        }
    }

    private companion object {
        val KEY_LLM_BASE_URL = stringPreferencesKey("llm_base_url")
        val KEY_LLM_PROVIDER_MODE = stringPreferencesKey("llm_provider_mode")
    }
}
