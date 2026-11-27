package gay.ian.bookworms.data.network

import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import java.net.InetAddress

/**
 * A started MockWebServer that serves HTTPS with a certificate for 127.0.0.1, and a client that
 * trusts it. The source clients accept HTTPS only, so their tests use this setup.
 */
internal fun httpsMockServer(): Pair<MockWebServer, OkHttpClient> {
    val certificate = HeldCertificate.Builder().addSubjectAlternativeName("127.0.0.1").build()
    val serverCertificates = HandshakeCertificates.Builder().heldCertificate(certificate).build()
    val clientCertificates = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
    val server = MockWebServer().apply {
        useHttps(serverCertificates.sslSocketFactory(), false)
        start(InetAddress.getByName("127.0.0.1"), 0)
    }
    return server to OkHttpClient.Builder().sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager).build()
}

/** The server by loopback IP, which its certificate names; the server's own URL can name the machine instead. */
internal fun MockWebServer.httpsUrl(path: String = "/") = "https://127.0.0.1:$port$path"

/**
 * This client with an interceptor that records each request's URL in `seen`, then sends the request
 * to `server` instead, so a test can check a client's production default URL without reaching it.
 */
internal fun OkHttpClient.routedTo(server: MockWebServer, seen: MutableList<HttpUrl>): OkHttpClient = newBuilder().addInterceptor { chain ->
    seen += chain.request().url
    val local = chain.request().url.newBuilder().host("127.0.0.1").port(server.port).build()
    chain.proceed(chain.request().newBuilder().url(local).build())
}.build()
