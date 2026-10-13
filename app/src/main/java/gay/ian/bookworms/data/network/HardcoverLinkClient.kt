package gay.ian.bookworms.data.network

import gay.ian.bookworms.domain.HardcoverLinkGateway
import gay.ian.bookworms.domain.LinkCode
import gay.ian.bookworms.domain.LinkPoll
import gay.ian.bookworms.domain.SourceFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Requests and polls Hardcover device codes. Responses are never logged; the approved token is
 * returned to the caller, which verifies the account before storing it in the Keystore vault.
 */
class HardcoverLinkClient(
    client: OkHttpClient = OkHttpClient(),
    base: String = "https://hardcover.app",
) : HardcoverLinkGateway {
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .callTimeout(30, TimeUnit.SECONDS).build()
    private val base = base.toHttpUrlOrNull()?.takeIf {
        it.isHttps || it.host in setOf("localhost", "127.0.0.1", "::1")
    } ?: throw IllegalArgumentException("Hardcover requires HTTPS.")
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun requestCode(): LinkCode {
        val (status, body) = post("oauth2/device", FormBody.Builder().add("client_id", CLIENT_ID).add("scope", SCOPES).build())
        if (status != 200) throw SourceFailure(SourceFailure.Kind.NETWORK, "Hardcover could not create a link code (HTTP $status). Try again.")
        val device = body?.string("device_code")
        val user = body?.string("user_code")
        if (device.isNullOrBlank() || user.isNullOrBlank() || user.length > 32) throw invalid()
        val interval = body["interval"]?.jsonPrimitive?.intOrNull ?: 5
        return LinkCode(device, user, interval.coerceIn(1, 60))
    }

    override suspend fun poll(deviceCode: String): LinkPoll {
        val form = FormBody.Builder()
            .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
            .add("device_code", deviceCode).add("client_id", CLIENT_ID).build()
        val (status, body) = post("oauth2/token", form)
        if (status == 200) {
            val token = body?.string("access_token")?.takeIf { it.isNotBlank() } ?: throw invalid()
            return LinkPoll.Approved(HardcoverClient.normalizeToken(token))
        }
        return when (body?.string("error")) {
            "authorization_pending" -> LinkPoll.Pending
            "slow_down" -> LinkPoll.SlowDown
            "expired_token" -> LinkPoll.Expired
            "access_denied" -> LinkPoll.Denied
            else -> throw SourceFailure(SourceFailure.Kind.NETWORK, "Hardcover could not complete linking (HTTP $status). Request a new code.")
        }
    }

    private suspend fun post(path: String, form: FormBody): Pair<Int, JsonObject?> = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(base.newBuilder().addPathSegments(path).build()).post(form)
            .header("User-Agent", "Bookworms/1.0 (read-only Android TV client)").build()
        try {
            http.newCall(request).awaitResponse().use { response ->
                val body = runCatching { json.parseToJsonElement(response.boundedBody(64_000)).jsonObject }.getOrNull()
                response.code to body
            }
        } catch (_: IOException) {
            throw SourceFailure(SourceFailure.Kind.NETWORK, "Hardcover could not be reached. Check your connection.")
        }
    }

    private fun JsonObject.string(key: String) = this[key]?.jsonPrimitive?.contentOrNull
    private fun invalid() = SourceFailure(SourceFailure.Kind.INVALID_DATA, "Hardcover returned an unexpected link response. Request a new code.")

    companion object {
        const val CLIENT_ID = "ca996be3-0df1-4cbf-819a-e17644fbcf38"
        const val SCOPES = "read:me:content read:library read:catalog:data read:social read:users"
    }
}
