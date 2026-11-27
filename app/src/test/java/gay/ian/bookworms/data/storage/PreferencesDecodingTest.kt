package gay.ian.bookworms.data.storage

import gay.ian.bookworms.domain.DateStyle
import gay.ian.bookworms.domain.Destination
import gay.ian.bookworms.domain.Preferences
import gay.ian.bookworms.domain.Sort
import org.junit.Assert.assertEquals
import org.junit.Test

class PreferencesDecodingTest {
    @Test fun `one unknown saved value falls back to its default and keeps the other choices`() {
        val saved = """{"sort":"FUTURE_SORT","reversed":true,"count":12,"dateStyle":"ISO","readerId":8,
            "enabledViews":["SHELF","FUTURE_VIEW","COMPARISON"],"ambientViews":["FUTURE_VIEW","SHARED"],
            "yearInReviewOffered":true,"friendsPicksOffered":true,"futureSetting":1}"""
        val preferences = DataStorePreferencesRepository.decode(saved)
        assertEquals(Sort.DATE_READ, preferences.sort)
        assertEquals(listOf(true, 12, DateStyle.ISO, 8L), listOf(preferences.reversed, preferences.count, preferences.dateStyle, preferences.readerId))
        assertEquals(setOf(Destination.SHELF, Destination.COMPARISON), preferences.enabledViews)
        assertEquals(setOf(Destination.SHARED), preferences.ambientViews)
    }

    @Test fun `unreadable or missing settings decode as the defaults`() {
        assertEquals(Preferences().migrated(), DataStorePreferencesRepository.decode(null))
        assertEquals(Preferences().migrated(), DataStorePreferencesRepository.decode("not json"))
    }
}
