package gay.ian.bookworms

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.SingletonImageLoader
import gay.ian.bookworms.data.DefaultArtworkRepository
import gay.ian.bookworms.data.DefaultLibraryRepository
import gay.ian.bookworms.data.HardcoverSession
import gay.ian.bookworms.data.network.CwaClient
import gay.ian.bookworms.data.network.HardcoverClient
import gay.ian.bookworms.data.network.HardcoverLinkClient
import gay.ian.bookworms.data.storage.BookwormsDatabase
import gay.ian.bookworms.data.storage.DataStorePreferencesRepository
import gay.ian.bookworms.data.storage.KeystoreCredentialRepository
import gay.ian.bookworms.domain.RequestRecord
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class BookwormsApplication : Application(), SingletonImageLoader.Factory {
    override fun newImageLoader(context: Context): ImageLoader = container.artwork.imageLoader
    val container: AppContainer by lazy { AppContainer(this) }
}

/** App-scoped repositories outlive activity recreation; no activity context is retained. */
class AppContainer(application: Application) {
    private val credentials = KeystoreCredentialRepository(application)
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .build()
    val artwork = DefaultArtworkRepository(application, credentials, client)
    val hardcoverLink = HardcoverLinkClient(client)
    /** The process's only spender of Hardcover refresh tokens; the app and its screensaver share it. */
    private val session = HardcoverSession(credentials, hardcoverLink::refresh, revoke = hardcoverLink::revoke)
    private var requestSink: ((RequestRecord) -> Unit)? = null
    val repository = DefaultLibraryRepository(
        database = BookwormsDatabase.create(application),
        preferences = DataStorePreferencesRepository(application),
        credentials = credentials,
        hardcover = HardcoverClient(client, { requestSink?.invoke(it) }, latest = session::latest, renew = session::renew),
        cwa = CwaClient(client, { requestSink?.invoke(it) }),
        artwork = artwork,
        session = session,
    ).also { repository -> requestSink = repository::recordRequest }
}
