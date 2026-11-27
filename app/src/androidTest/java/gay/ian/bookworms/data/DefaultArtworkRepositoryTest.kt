package gay.ian.bookworms.data

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import gay.ian.bookworms.domain.Book
import gay.ian.bookworms.domain.CredentialRepository
import gay.ian.bookworms.domain.Source
import gay.ian.bookworms.domain.SourceConfiguration
import kotlinx.coroutines.runBlocking
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Exercises real image preparation while every HTTP response stays inside an application interceptor. */
@RunWith(AndroidJUnit4::class)
class DefaultArtworkRepositoryTest {
    private lateinit var context: Context
    private lateinit var ownedCache: File
    private lateinit var imageBytes: ByteArray
    private lateinit var artwork: DefaultArtworkRepository
    private val requests = CopyOnWriteArrayList<Request>()
    private val credentialReads = AtomicInteger()
    private val password = "fictional-artwork-password"
    private val configuration = SourceConfiguration(
        source = Source.CWA, accountId = "fictional-account", server = "https://catalog.example.test/books", username = "fictional-reader",
    )

    @Before fun setup() {
        val application = ApplicationProvider.getApplicationContext<Context>()
        ownedCache = File(application.cacheDir, "artwork-contract-${UUID.randomUUID()}").apply { mkdirs() }
        context = object : ContextWrapper(application) {
            override fun getCacheDir(): File = ownedCache
        }
        val bitmap = Bitmap.createBitmap(64, 96, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(120, 60, 30)) }
        try {
            imageBytes = ByteArrayOutputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            }
        } finally { bitmap.recycle() }
    }

    @After fun cleanup() {
        if (::artwork.isInitialized) artwork.imageLoader.shutdown()
        ownedCache.deleteRecursively()
    }

    private fun createArtwork(respond: (Request) -> Response = ::imageResponse) {
        val vault = object : CredentialRepository {
            override suspend fun read(source: Source): String {
                assertEquals(Source.CWA, source)
                credentialReads.incrementAndGet()
                return password
            }
            override suspend fun write(source: Source, secret: String) = Unit
            override suspend fun remove(source: Source) = Unit
            override suspend fun replace(source: Source, expected: String, secret: String) = error("Artwork never renews logins")
        }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            // Never call proceed: these tests cannot reach DNS, sockets, or a real service.
            respond(request)
        }.build()
        // Ample free space, so browsing covers download whatever the test device's disk holds.
        artwork = DefaultArtworkRepository(context, vault, client, freeSpace = { Long.MAX_VALUE })
    }

    private fun imageResponse(request: Request): Response = Response.Builder()
        .request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture image")
        .body(imageBytes.toResponseBody("image/png".toMediaType())).build()

    private fun redirectResponse(request: Request, location: String): Response = Response.Builder()
        .request(request).protocol(Protocol.HTTP_1_1).code(302).message("Fixture redirect")
        .header("Location", location).body(ByteArray(0).toResponseBody()).build()

    private fun cwaBook(id: Long = 1) = Book(
        id = 1_000_000_000_000_000 + id, title = "Fictional artwork $id", sources = setOf(Source.CWA),
        coverSource = Source.CWA, coverUrl = "${configuration.server}/covers/$id.png", isOwned = true,
    )

    @Test fun preparedCoversRemainLocalAcrossBrowsingDetailsAndRepeatedPreparation() = runBlocking {
        createArtwork()
        val book = Book(1, "A fictional cover", coverUrl = "https://covers.example.test/book.png")
        val config = SourceConfiguration(Source.HARDCOVER, "123")
        artwork.prepare(listOf(book), listOf(config))
        val path = artwork.cachedPath(book, listOf(config))
        assertNotNull("Preparation should produce a usable local image", path)
        assertTrue(File(path!!).isFile)
        val decoded = requireNotNull(BitmapFactory.decodeFile(path))
        assertEquals(64, decoded.width)
        assertEquals(96, decoded.height)
        decoded.recycle()
        repeat(100) { assertEquals(path, artwork.cachedPath(book, listOf(config))) }
        artwork.prepare(listOf(book), listOf(config))
        assertEquals("Focus, details, and already-prepared covers must not fetch again", 1, requests.size)
        assertEquals(0, credentialReads.get())
        assertNull(requests.single().header("Authorization"))
    }

    @Test fun preparedCoversKnowTheirProportionsUntilInvalidated() = runBlocking {
        // Not 2:3, so the measured ratio cannot be mistaken for the default.
        val bitmap = Bitmap.createBitmap(64, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(30, 60, 120)) }
        imageBytes = try { ByteArrayOutputStream().use { output -> check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)); output.toByteArray() } } finally { bitmap.recycle() }
        createArtwork()
        val book = Book(1, "A fictional cover", coverUrl = "https://covers.example.test/book.png")
        val config = SourceConfiguration(Source.HARDCOVER, "123")
        artwork.prepare(listOf(book), listOf(config))
        val cover = requireNotNull(artwork.cachedCover(book, listOf(config)))
        assertEquals(cover.path, artwork.cachedPath(book, listOf(config)))
        assertEquals(.8f, requireNotNull(cover.ratio), .001f)
        // Another account's lookup misses the index and that account's partition.
        assertNull(artwork.cachedCover(book, listOf(config.copy(accountId = "456"))))
        artwork.invalidate(Source.HARDCOVER)
        assertNull(artwork.cachedCover(book, listOf(config)))
    }

    @Test fun authenticatedRedirectWithinConfiguredBaseKeepsCredentials() = runBlocking {
        createArtwork { request ->
            if (request.url.encodedPath.endsWith(".png")) redirectResponse(request, "/books/prepared/cover.jpg")
            else imageResponse(request)
        }
        val book = cwaBook()
        artwork.prepare(listOf(book), listOf(configuration))
        assertNotNull(artwork.cachedPath(book, listOf(configuration)))
        assertEquals(listOf("/books/covers/1.png", "/books/prepared/cover.jpg"), requests.map { it.url.encodedPath })
        val expected = Credentials.basic(configuration.username, password, Charsets.UTF_8)
        requests.forEach { assertEquals(expected, it.header("Authorization")) }
        assertEquals(1, credentialReads.get())
    }

    @Test fun hardcoverCoverFallsBackToAlternateAndRetriesNetworkFailuresOnce() = runBlocking {
        var failures = 1
        createArtwork { request ->
            when {
                request.url.encodedPath == "/missing.png" -> Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(404).message("Missing").body(ByteArray(0).toResponseBody()).build()
                failures-- > 0 -> throw java.io.IOException("Fixture network failure")
                else -> imageResponse(request)
            }
        }
        val config = SourceConfiguration(Source.HARDCOVER, "123")
        val book = Book(1, "Fallback", coverUrl = "https://covers.example.test/missing.png", alternateCoverUrl = "https://covers.example.test/alternate.png")
        artwork.prepare(listOf(book), listOf(config))
        assertNotNull(artwork.cachedPath(book, listOf(config)))
        assertEquals(listOf("/missing.png", "/alternate.png", "/missing.png", "/alternate.png"), requests.map { it.url.encodedPath })
    }

    @Test fun authenticatedRedirectsCannotLeaveOriginOrConfiguredBasePath() = runBlocking {
        val destinations = listOf(
            "https://other.example.test/books/cover.jpg",
            "https://catalog.example.test/another-app/cover.jpg",
            "http://catalog.example.test/books/cover.jpg",
            "https://catalog.example.test:8443/books/cover.jpg",
            "https://embedded:credentials@catalog.example.test/books/cover.jpg",
        )
        createArtwork { request ->
            val index = request.url.pathSegments.last().substringBefore('.').toInt() - 1
            redirectResponse(request, destinations[index])
        }
        destinations.indices.forEach { index ->
            val book = cwaBook(index + 1L)
            artwork.prepare(listOf(book), listOf(configuration))
            assertNull("Rejected redirect must leave a placeholder", artwork.cachedPath(book, listOf(configuration)))
        }
        assertEquals("No redirected destination should receive a request", destinations.size, requests.size)
        requests.forEach { request ->
            assertEquals("catalog.example.test", request.url.host)
            assertEquals(443, request.url.port)
            assertTrue(request.url.isHttps)
            assertTrue(request.url.encodedPath.startsWith("/books/covers/"))
        }
    }

    @Test fun coversOutsidePolicyNeverStartRequestsOrReadCredentials() = runBlocking {
        createArtwork()
        val outside = cwaBook().copy(coverUrl = "https://other.example.test/books/covers/1.png")
        val insecure = cwaBook().copy(coverUrl = "http://catalog.example.test/books/covers/1.png")
        val siblingApp = cwaBook().copy(coverUrl = "https://catalog.example.test/another-app/covers/1.png")
        artwork.prepare(listOf(outside, insecure, siblingApp), listOf(configuration))
        artwork.prepare(listOf(cwaBook()), listOf(configuration.copy(requiresVerification = true)))
        artwork.prepare(listOf(cwaBook()), listOf(configuration.copy(enabled = false)))
        listOf(outside, insecure, siblingApp).forEach { assertNull(artwork.cachedPath(it, listOf(configuration))) }
        assertEquals(0, requests.size)
        assertEquals(0, credentialReads.get())
    }

    @Test fun invalidationDeletesOnlyTheSelectedSourcePartition() = runBlocking {
        createArtwork()
        val hardcover = Book(1, "A fictional cover", coverUrl = "https://covers.example.test/book.png")
        val hardcoverConfig = SourceConfiguration(Source.HARDCOVER, "123")
        artwork.prepare(listOf(hardcover, cwaBook()), listOf(hardcoverConfig, configuration))
        val public = File(requireNotNull(artwork.cachedPath(hardcover, listOf(hardcoverConfig))))
        val protected = File(requireNotNull(artwork.cachedPath(cwaBook(), listOf(configuration))))
        artwork.invalidate(Source.CWA)
        assertFalse(protected.exists())
        assertNull(artwork.cachedPath(cwaBook(), listOf(configuration)))
        assertTrue(public.isFile)
        assertEquals(public.absolutePath, artwork.cachedPath(hardcover, listOf(hardcoverConfig)))
    }

    @Test fun browsingCoversAreFoundFromMemoryAndLeaveWithTheirFiles() = runBlocking {
        createArtwork()
        val config = SourceConfiguration(Source.HARDCOVER, "123")
        val cover = "https://covers.example.test/sequel.png"
        val unowned = Book(2, "A fictional sequel", coverUrl = cover)
        artwork.prefetchBrowsing(listOf(cover), listOf(config))
        val path = requireNotNull(artwork.cachedCover(unowned, listOf(config))).path
        assertTrue(File(path).isFile)
        // An unchanged list downloads nothing again.
        artwork.prefetchBrowsing(listOf(cover), listOf(config))
        assertEquals(1, requests.size)
        // A list without the cover removes its file and its index entry.
        artwork.prefetchBrowsing(emptyList(), listOf(config))
        assertFalse(File(path).exists())
        assertNull(artwork.cachedCover(unowned, listOf(config)))
    }

    @Test fun unverifiedAccountCannotReuseProtectedArtworkOrReadItsCredential() = runBlocking {
        createArtwork()
        val book = cwaBook()
        artwork.prepare(listOf(book), listOf(configuration))
        assertNotNull(artwork.cachedPath(book, listOf(configuration)))
        assertEquals(1, requests.size)
        assertEquals(1, credentialReads.get())
        val unverified = configuration.copy(requiresVerification = true)
        repeat(10) { assertNull(artwork.cachedPath(book, listOf(unverified))) }
        artwork.prepare(listOf(book, cwaBook(2)), listOf(unverified))
        assertEquals(1, requests.size)
        assertEquals(1, credentialReads.get())
        // A different account using the same cover URL also cannot reuse the existing partition.
        assertNull(artwork.cachedPath(book, listOf(configuration.copy(accountId = "another-fictional-account"))))
        assertNotNull(artwork.cachedPath(book, listOf(configuration)))
    }
}
