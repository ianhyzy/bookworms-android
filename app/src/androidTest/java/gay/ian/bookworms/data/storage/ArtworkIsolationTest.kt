package gay.ian.bookworms.data.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import gay.ian.bookworms.data.DefaultArtworkRepository
import gay.ian.bookworms.domain.*
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ArtworkIsolationTest {
    @Test fun crossOriginAndUnverifiedArtworkCannotReadCredentialsOrStartRequests() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var requests = 0
        var secretReads = 0
        val vault = object : CredentialRepository {
            override suspend fun read(source: Source): String { secretReads++; return "fictional" }
            override suspend fun write(source: Source, secret: String) = Unit
            override suspend fun remove(source: Source) = Unit
        }
        val client = OkHttpClient.Builder().eventListener(object : EventListener() {
            override fun callStart(call: Call) { requests++ }
        }).build()
        val cache = DefaultArtworkRepository(context, vault, client)
        val account = SourceConfiguration(Source.CWA, "fictional-account", server = "https://library.example.org", username = "reader")
        val book = Book(1, "A fictional title", sources = setOf(Source.CWA), coverSource = Source.CWA, coverUrl = "https://other.example.org/cover.jpg")
        cache.prepare(listOf(book), listOf(account))
        assertNull(cache.cachedPath(book, listOf(account)))
        val sameOrigin = book.copy(coverUrl = "https://library.example.org/cover.jpg")
        cache.prepare(listOf(sameOrigin), listOf(account.copy(requiresVerification = true)))
        cache.prepare(listOf(sameOrigin.copy(coverUrl = "http://library.example.org/cover.jpg")), listOf(account))
        cache.prepare(listOf(sameOrigin), listOf(account.copy(server = "https://library.example.org/books")))
        assertEquals(0, requests)
        assertEquals(0, secretReads)
        cache.imageLoader.shutdown()
    }

    @Test fun invalidationDeletesOnlyTheSelectedSourcePartition() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val vault = object : CredentialRepository {
            override suspend fun read(source: Source): String? = null
            override suspend fun write(source: Source, secret: String) = Unit
            override suspend fun remove(source: Source) = Unit
        }
        val cache = DefaultArtworkRepository(context, vault)
        val root = File(context.cacheDir, "prepared_covers")
        val protected = File(root, "cwa_test-owned.jpg").apply { writeText("fixture") }
        val public = File(root, "hardcover_test-owned.jpg").apply { writeText("fixture") }
        try {
            cache.invalidate(Source.CWA)
            assertFalse(protected.exists())
            assertTrue(public.exists())
        } finally { protected.delete(); public.delete(); cache.imageLoader.shutdown() }
    }
}
