package gay.ian.bookworms.data.storage

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import gay.ian.bookworms.domain.Preferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.bookwormsPreferences by preferencesDataStore(name = "bookworms_preferences")

/** Saves preferences in DataStore and publishes them; [initialize] loads the saved copy before first use. */
class DataStorePreferencesRepository(context: Context) {
    private val store = context.applicationContext.bookwormsPreferences
    private val value = MutableStateFlow(Preferences())
    val preferences = value.asStateFlow()
    private val key = stringPreferencesKey("settings_v1")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    suspend fun initialize() {
        val encoded = store.data.first()[key]
        value.value = encoded?.let { runCatching { json.decodeFromString<Preferences>(it).migrated().validated() }.getOrNull() }
            ?: Preferences().migrated()
    }

    suspend fun update(preferences: Preferences) {
        val validated = preferences.migrated().validated()
        store.edit { it[key] = json.encodeToString(validated) }
        value.value = validated
    }
}
