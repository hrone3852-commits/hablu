package com.example.vr

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.vrSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "vr_player_settings"
)

class VrPreferencesRepository(private val context: Context) {

    private object Keys {
        val ZOOM = floatPreferencesKey("zoom")
        val IPD = floatPreferencesKey("ipd")
        val V_OFFSET = floatPreferencesKey("v_offset")
        val VIGNETTE = booleanPreferencesKey("vignette")
        val LOOP = booleanPreferencesKey("loop")
    }

    val settingsFlow: Flow<VrSettings> = context.vrSettingsDataStore.data
        .catch { e ->
            if (e is IOException) {
                emit(androidx.datastore.preferences.core.emptyPreferences())
            } else {
                throw e
            }
        }
        .map { prefs ->
            VrSettings(
                zoom = (prefs[Keys.ZOOM] ?: VrSettings.DEFAULT_ZOOM)
                    .coerceIn(VrSettings.MIN_ZOOM, VrSettings.MAX_ZOOM),
                ipd = (prefs[Keys.IPD] ?: VrSettings.DEFAULT_IPD)
                    .coerceIn(VrSettings.MIN_IPD, VrSettings.MAX_IPD),
                vOffset = (prefs[Keys.V_OFFSET] ?: VrSettings.DEFAULT_V_OFFSET)
                    .coerceIn(VrSettings.MIN_V_OFFSET, VrSettings.MAX_V_OFFSET),
                vignette = prefs[Keys.VIGNETTE] ?: false,
                loop = prefs[Keys.LOOP] ?: true,
            )
        }

    suspend fun saveSettings(settings: VrSettings) {
        context.vrSettingsDataStore.edit { prefs ->
            prefs[Keys.ZOOM] = settings.zoom
            prefs[Keys.IPD] = settings.ipd
            prefs[Keys.V_OFFSET] = settings.vOffset
            prefs[Keys.VIGNETTE] = settings.vignette
            prefs[Keys.LOOP] = settings.loop
        }
    }
}
