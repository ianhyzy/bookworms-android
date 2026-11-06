package gay.ian.bookworms.data.storage

import gay.ian.bookworms.domain.*
import gay.ian.bookworms.domain.Collection
import org.junit.Assert.*
import org.junit.Test

class JsonBackupRepositoryTest {
    private val codec = JsonBackupRepository()
    private val book = Book(9_007_199_254_740_993L, "A sample book", personalRating = 4.5, coverUrl = "https://covers.example.org/1.jpg")
    private val archive = BackupArchive(exportedAt = 1234, preferences = Preferences(),
        configurations = listOf(SourceConfiguration(Source.HARDCOVER, "42")),
        snapshots = listOf(SourceSnapshot(Source.HARDCOVER, "42", listOf(book), 123)))

    @Test fun roundTripPreservesLongIdentifiersAndSettings() {
        assertEquals(archive, codec.decode(codec.encode(archive)))
    }
    @Test fun roundTripPreservesCustomFontStyleAndDateFormat() {
        val custom = archive.copy(preferences = Preferences(
            fontStyle = FontStyle.SANS_SERIF,
            dateFormat = DateFormat.ISO,
            collection = Collection.OWNED,
        ))
        assertEquals(custom, codec.decode(codec.encode(custom)))
    }
    @Test fun rejectsTruncatedArchive() { rejects { codec.decode(codec.encode(archive).dropLast(10).toByteArray()) } }
    @Test fun rejectsUnknownSchema() { rejects { codec.encode(archive.copy(schemaVersion = 2)) } }
    @Test fun rejectsMismatchedSnapshotAccount() {
        rejects { codec.encode(archive.copy(snapshots = listOf(archive.snapshots.single().copy(accountId = "99")))) }
    }
    @Test fun rejectsDuplicateSources() { rejects { codec.encode(archive.copy(configurations = archive.configurations + archive.configurations)) } }
    @Test fun rejectsDuplicateBookIds() {
        rejects { codec.encode(archive.copy(snapshots = listOf(archive.snapshots.single().copy(books = listOf(book, book))))) }
    }
    @Test fun rejectsCredentialsInServerUrl() {
        rejects { codec.encode(archive.copy(configurations = listOf(SourceConfiguration(Source.CWA, "a".repeat(64), server = "https://name:password@library.example.org", username = "reader")), snapshots = emptyList())) }
    }
    @Test fun rejectsInvalidPreferencesInsteadOfSilentlyNormalizingImport() {
        rejects { codec.encode(archive.copy(preferences = Preferences(count = 200))) }
    }
    @Test fun rejectsNaNRatingAndOversizedDescriptions() {
        for (bad in listOf(book.copy(personalRating = Double.NaN), book.copy(description = "x".repeat(200_001)))) {
            rejects { codec.encode(archive.copy(snapshots = listOf(archive.snapshots.single().copy(books = listOf(bad))))) }
        }
    }
    @Test fun rejectsOversizedInputBeforeParsing() { rejects { codec.decode(ByteArray(JsonBackupRepository.MAX_BYTES + 1)) } }
    @Test fun rejectsUnexpectedCredentialFields() {
        val original = codec.encode(archive).toString(Charsets.UTF_8)
        val modified = original.dropLast(1) + ",\"token\":\"fictional\"}"
        rejects { codec.decode(modified.toByteArray()) }
    }
    @Test fun rejectsCwaIdentityThatDoesNotMatchServerAndUsername() {
        val invalid = archive.copy(configurations = listOf(SourceConfiguration(Source.CWA, "a".repeat(64),
            server = "https://library.example.org", username = "reader")), snapshots = emptyList())
        rejects { codec.encode(invalid) }
    }
    @Test fun archiveHasNoCredentialOrSocialFields() {
        val output = codec.encode(archive).toString(Charsets.UTF_8)
        assertFalse(output.contains("password")); assertFalse(output.contains("token"))
        assertFalse(output.contains("activities")); assertFalse(output.contains("requests"))
    }
    private fun rejects(block: () -> Unit) {
        try { block(); fail("Expected validation failure") } catch (_: IllegalArgumentException) { }
    }
}
