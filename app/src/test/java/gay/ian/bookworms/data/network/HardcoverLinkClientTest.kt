package gay.ian.bookworms.data.network

import gay.ian.bookworms.domain.HardcoverLogin
import gay.ian.bookworms.domain.LinkPoll
import gay.ian.bookworms.domain.SourceFailure
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class HardcoverLinkClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: HardcoverLinkClient
    // Addressed by loopback IP: the client allows plain HTTP only for loopback, and the server's own URL can name the machine instead.
    @Before fun setup() { server = MockWebServer(); server.start(java.net.InetAddress.getByName("127.0.0.1"), 0); client = HardcoverLinkClient(base = "http://127.0.0.1:${server.port}/", now = { 1_000L }) }
    @After fun cleanup() { server.shutdown() }
    private fun respond(code: Int, body: String) { server.enqueue(MockResponse().setResponseCode(code).setBody(body)) }

    @Test fun `requests a device code with the read-only scopes`() = runBlocking {
        respond(200, """{"device_code":"fixture-device","user_code":"ABCD-1234","verification_uri":"https://hardcover.app/link","expires_in":600,"interval":7}""")
        val code = client.requestCode()
        assertEquals("ABCD-1234", code.userCode)
        assertEquals(7, code.intervalSeconds)
        assertNull(code.pageUrl)
        assertFalse(code.toString().contains("fixture-device"))
        val request = server.takeRequest()
        assertEquals("/oauth2/device", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("client_id=${HardcoverLinkClient.CLIENT_ID}"))
        assertTrue(body.contains("read%3Asocial"))
    }

    @Test fun `requests codes from Hardcover's API host by default`() = runBlocking {
        var url: String? = null
        // Records the default URL, then sends the request to the mock server instead of Hardcover.
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            url = chain.request().url.toString()
            val local = chain.request().url.newBuilder().scheme("http").host("127.0.0.1").port(server.port).build()
            chain.proceed(chain.request().newBuilder().url(local).build())
        }.build()
        respond(503, "{}")
        try { HardcoverLinkClient(client = transport).requestCode(); fail("Expected a failure") } catch (error: SourceFailure) { assertEquals(SourceFailure.Kind.NETWORK, error.kind) }
        assertEquals("https://api.hardcover.app/oauth2/device", url)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/oauth2/device", request.path)
    }

    @Test fun `revoke ends the login with its refresh token and reports a refusal`() = runBlocking {
        respond(200, "")
        respond(503, "{}")
        client.revoke("fixture-refresh")
        val request = server.takeRequest()
        assertEquals("/oauth2/revoke", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("token=fixture-refresh"))
        assertTrue(body.contains("token_type_hint=refresh_token"))
        assertTrue(body.contains("client_id=${HardcoverLinkClient.CLIENT_ID}"))
        try { client.revoke("fixture-refresh"); fail("Expected a failure") } catch (error: SourceFailure) { assertEquals(SourceFailure.Kind.NETWORK, error.kind) }
        assertEquals(2, server.requestCount)
    }

    @Test fun `maps every RFC 8628 polling state`() = runBlocking {
        respond(400, """{"error":"authorization_pending"}""")
        respond(400, """{"error":"slow_down"}""")
        respond(400, """{"error":"expired_token"}""")
        respond(400, """{"error":"access_denied"}""")
        respond(200, """{"access_token":"fixture-oauth-token","token_type":"Bearer"}""")
        assertEquals(LinkPoll.Pending, client.poll("fixture-device"))
        assertEquals(LinkPoll.SlowDown, client.poll("fixture-device"))
        assertEquals(LinkPoll.Expired, client.poll("fixture-device"))
        assertEquals(LinkPoll.Denied, client.poll("fixture-device"))
        assertEquals("fixture-oauth-token", (client.poll("fixture-device") as LinkPoll.Approved).login.accessToken)
        assertTrue(server.takeRequest().body.readUtf8().contains("grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Adevice_code"))
    }

    @Test fun `rejects unknown errors and header-unsafe tokens`() = runBlocking {
        respond(500, "{}")
        respond(200, """{"access_token":"bad token"}""")
        for (expected in listOf(SourceFailure.Kind.NETWORK, SourceFailure.Kind.INVALID_INPUT)) {
            try { client.poll("fixture-device"); fail("Expected $expected") } catch (error: SourceFailure) { assertEquals(expected, error.kind) }
        }
    }

    @Test fun `only a prefilled page on Hardcover's own site becomes the sign-in QR code`() = runBlocking {
        respond(200, """{"device_code":"fixture-device","user_code":"ABCD-1234","verification_uri_complete":"https://hardcover.app/link?code=ABCD-1234"}""")
        respond(200, """{"device_code":"fixture-device","user_code":"ABCD-1234","verification_uri_complete":"https://hardcover.example/link?code=ABCD-1234"}""")
        respond(200, """{"device_code":"fixture-device","user_code":"ABCD-1234","verification_uri_complete":"http://hardcover.app/link"}""")
        respond(200, """{"device_code":"fixture-device","user_code":"ABCD-1234","verification_uri_complete":"https://hardcover.app/link?code=${"A".repeat(300)}"}""")
        assertEquals("https://hardcover.app/link?code=ABCD-1234", client.requestCode().pageUrl)
        repeat(3) { assertNull(client.requestCode().pageUrl) }
    }

    @Test fun `approval keeps the refresh token and when the access token expires`() = runBlocking {
        respond(200, """{"access_token":"fixture-access","refresh_token":"fixture-refresh","expires_in":604800,"token_type":"Bearer"}""")
        val login = (client.poll("fixture-device") as LinkPoll.Approved).login
        assertEquals(HardcoverLogin("fixture-access", "fixture-refresh", 1_000L + 604_800_000L), login)
    }

    @Test fun `refresh spends the refresh token and keeps it only when Hardcover sends no replacement`() = runBlocking {
        respond(200, """{"access_token":"fixture-access-2","refresh_token":"fixture-refresh-2","expires_in":604800}""")
        respond(200, """{"access_token":"fixture-access-3"}""")
        assertEquals(HardcoverLogin("fixture-access-2", "fixture-refresh-2", 1_000L + 604_800_000L), client.refresh("fixture-refresh-1"))
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("grant_type=refresh_token") && body.contains("refresh_token=fixture-refresh-1") && body.contains("client_id=${HardcoverLinkClient.CLIENT_ID}"))
        assertEquals(HardcoverLogin("fixture-access-3", "fixture-refresh-2"), client.refresh("fixture-refresh-2"))
    }

    @Test fun `a token reply whose fields are not text is invalid data`() = runBlocking {
        respond(200, """{"access_token":{"value":"fixture-access"},"refresh_token":"fixture-refresh"}""")
        respond(200, """{"access_token":"fixture-access","refresh_token":["fixture-refresh"]}""")
        respond(200, """{"access_token":12345,"refresh_token":"fixture-refresh"}""")
        respond(200, """{"access_token":"fixture-access","refresh_token":true}""")
        respond(400, """{"error":400}""")
        repeat(5) {
            try { client.refresh("fixture-refresh-1"); fail("Expected invalid data") } catch (error: SourceFailure) { assertEquals(SourceFailure.Kind.INVALID_DATA, error.kind) }
        }
    }

    @Test fun `a refused refresh asks to reconnect while failures that may pass keep the login`() = runBlocking {
        val replies = listOf(
            400 to """{"error":"invalid_grant"}""", 401 to """{"error":"invalid_grant"}""",
            401 to """{"error":"invalid_client"}""", 400 to """{"error":"unsupported_grant_type"}""",
            400 to "<html>Bad request</html>", 503 to "{}", 429 to """{"error":"slow_down"}""",
        )
        replies.forEach { (code, body) -> respond(code, body) }
        val expected = List(2) { SourceFailure.Kind.AUTHENTICATION } + List(5) { SourceFailure.Kind.NETWORK }
        for ((index, kind) in expected.withIndex()) {
            try { client.refresh("fixture-refresh"); fail("Expected $kind for ${replies[index]}") } catch (error: SourceFailure) { assertEquals("${replies[index]}", kind, error.kind) }
        }
    }
}
