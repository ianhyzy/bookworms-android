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

    suspend fun initialize() { value.value = decode(store.data.first()[key]) }

    /** Saves `preferences` as given; the library repository validates every change it saves. */
    suspend fun update(preferences: Preferences) {
        store.edit { it[key] = json.encodeToString(preferences) }
        value.value = preferences
    }

    companion object {
        /**
         * Reads unknown keys and unknown enum values, as after a downgrade, as their defaults, and
         * [Preferences]' view sets drop views they don't know, so one unknown value keeps the
         * other choices.
         */
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }

        /** The saved preferences, or the defaults when none are saved or they can't be read at all. */
        internal fun decode(encoded: String?): Preferences =
            encoded?.let { runCatching { json.decodeFromString<Preferences>(it) }.getOrNull() }?.migrated()?.validated()
                ?: Preferences().migrated()
    }
}
