package gay.ian.bookworms.data.storage

import android.content.Context
import androidx.room.*

/** Full snapshots are committed as a unit; an incomplete page never replaces offline data. */
@Entity(tableName = "sources")
data class SourceRow(
    @PrimaryKey val source: String,
    val configuration: String,
    val snapshot: String? = null,
    val failedAt: Long = 0,
)
@Entity(tableName = "social")
data class SocialRow(@PrimaryKey val id: Int = 1, val payload: String)

@Dao
abstract class BookwormsDao {
    @Query("SELECT source, configuration, NULL AS snapshot, failedAt FROM sources ORDER BY source")
    protected abstract suspend fun sourceHeaders(): List<SourceRow>
    @Query("SELECT length(snapshot) FROM sources WHERE source = :source")
    protected abstract suspend fun snapshotLength(source: String): Int?
    @Query("SELECT substr(snapshot, :start, :size) FROM sources WHERE source = :source")
    protected abstract suspend fun snapshotChunk(source: String, start: Int, size: Int): String?

    /** Complete libraries can exceed a CursorWindow even though SQLite accepts the write. */
    @Transaction
    open suspend fun sources(): List<SourceRow> = sourceHeaders().map { row ->
        val length = snapshotLength(row.source)
        row.copy(snapshot = length?.let { readPayload(it) { start, size -> snapshotChunk(row.source, start, size) } })
    }
    @Insert(onConflict = OnConflictStrategy.REPLACE) abstract suspend fun putSource(row: SourceRow)
    @Query("DELETE FROM sources WHERE source = :source") abstract suspend fun deleteSource(source: String)

    @Query("SELECT length(payload) FROM social WHERE id = 1")
    protected abstract suspend fun socialLength(): Int?
    @Query("SELECT substr(payload, :start, :size) FROM social WHERE id = 1")
    protected abstract suspend fun socialChunk(start: Int, size: Int): String?
    @Transaction
    open suspend fun social(): SocialRow? = socialLength()?.let { length ->
        SocialRow(payload = readPayload(length, ::socialChunk))
    }
    @Insert(onConflict = OnConflictStrategy.REPLACE) abstract suspend fun putSocial(row: SocialRow)
    @Query("DELETE FROM social") abstract suspend fun clearSocial()

    private suspend fun readPayload(length: Int, chunk: suspend (Int, Int) -> String?): String {
        val result = StringBuilder(length)
        var start = 1
        // SQL length/substr both count Unicode code points, so emoji are never split or skipped.
        // 128 Ki characters also bounds the worst-case UTF-8 result well below a cursor window.
        while (start <= length) {
            val part = chunk(start, 128 * 1024)
            check(!part.isNullOrEmpty()) { "The saved library could not be read completely." }
            result.append(part)
            start += 128 * 1024
        }
        return result.toString()
    }
}

/** Version 2 drops `restore_journal`, an unused version 1 table; saved sources and social data carry over. */
@Database(
    entities = [SourceRow::class, SocialRow::class], version = 2, exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2, spec = BookwormsDatabase.DropRestoreJournal::class)],
)
abstract class BookwormsDatabase : RoomDatabase() {
    abstract fun records(): BookwormsDao
    @DeleteTable(tableName = "restore_journal")
    class DropRestoreJournal : androidx.room.migration.AutoMigrationSpec
    companion object {
        fun create(context: Context): BookwormsDatabase = Room.databaseBuilder(
            context.applicationContext, BookwormsDatabase::class.java, "bookworms.db",
        ).build()
    }
}
