package gay.ian.bookworms.data.network

import gay.ian.bookworms.domain.LinkPoll
import gay.ian.bookworms.domain.SourceFailure
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class HardcoverLinkClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: HardcoverLinkClient
    @Before fun setup() { server = MockWebServer(); server.start(); client = HardcoverLinkClient(base = server.url("/").toString()) }
    @After fun cleanup() { server.shutdown() }
    private fun respond(code: Int, body: String) { server.enqueue(MockResponse().setResponseCode(code).setBody(body)) }

    @Test fun `requests a device code with the read-only scopes`() = runBlocking {
        respond(200, """{"device_code":"fixture-device","user_code":"ABCD-1234","verification_uri":"https://hardcover.app/link","expires_in":600,"interval":7}""")
        val code = client.requestCode()
        assertEquals("ABCD-1234", code.userCode)
        assertEquals(7, code.intervalSeconds)
        assertFalse(code.toString().contains("fixture-device"))
        val request = server.takeRequest()
        assertEquals("/oauth2/device", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("client_id=${HardcoverLinkClient.CLIENT_ID}"))
        assertTrue(body.contains("read%3Asocial"))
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
        assertEquals("fixture-oauth-token", (client.poll("fixture-device") as LinkPoll.Approved).token)
        assertTrue(server.takeRequest().body.readUtf8().contains("grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Adevice_code"))
    }

    @Test fun `rejects unknown errors and header-unsafe tokens`() = runBlocking {
        respond(500, "{}")
        respond(200, """{"access_token":"bad token"}""")
        for (expected in listOf(SourceFailure.Kind.NETWORK, SourceFailure.Kind.INVALID_INPUT)) {
            try { client.poll("fixture-device"); fail("Expected $expected") } catch (error: SourceFailure) { assertEquals(expected, error.kind) }
        }
    }
}
