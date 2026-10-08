package gay.ian.bookworms.data.storage

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseMigrationTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), BookwormsDatabase::class.java)

    @Test fun version2KeepsSavedLibrariesAndDropsTheRestoreJournal() {
        helper.createDatabase(NAME, 1).use { db ->
            db.execSQL("INSERT INTO sources (source, configuration, snapshot, failedAt) VALUES ('HARDCOVER', '{}', 'fictional snapshot', 0)")
            db.execSQL("INSERT INTO social (id, payload) VALUES (1, 'fictional social')")
            db.execSQL("INSERT INTO restore_journal (id, previous) VALUES (1, 'fictional journal')")
        }
        helper.runMigrationsAndValidate(NAME, 2, true).use { db ->
            db.query("SELECT snapshot FROM sources").use { it.moveToFirst(); assertEquals("fictional snapshot", it.getString(0)) }
            db.query("SELECT payload FROM social").use { it.moveToFirst(); assertEquals("fictional social", it.getString(0)) }
            db.query("SELECT name FROM sqlite_master WHERE name = 'restore_journal'").use { assertFalse(it.moveToFirst()) }
        }
    }

    private companion object { const val NAME = "migration-test.db" }
}
