package gay.ian.bookworms.data.network

import gay.ian.bookworms.domain.HardcoverLinkGateway
import gay.ian.bookworms.domain.HardcoverLogin
import gay.ian.bookworms.domain.LinkCode
import gay.ian.bookworms.domain.LinkPoll
import gay.ian.bookworms.domain.SourceFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/**
 * Requests and polls Hardcover device codes and renews the logins they approve. Responses are
 * never logged; the approved login is returned to the caller, which verifies the account before
 * storing it in the Keystore vault. `base` defaults to the host of Hardcover's documented OAuth
 * endpoints, `oauth2/device` and `oauth2/token`, which the Apple apps use too.
 */
class HardcoverLinkClient(
    client: OkHttpClient = OkHttpClient(),
    base: String = "https://api.hardcover.app",
    private val now: () -> Long = System::currentTimeMillis,
) : HardcoverLinkGateway {
    private val http = client.noRedirects()
    private val base = hardcoverUrl(base)
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun requestCode(): LinkCode {
        val (status, body) = post("oauth2/device", FormBody.Builder().add("client_id", CLIENT_ID).add("scope", SCOPES).build())
        if (status != 200) throw SourceFailure(SourceFailure.Kind.NETWORK, "Hardcover could not create a link code (HTTP $status). Try again.")
        val device = body?.string("device_code")
        val user = body?.string("user_code")
        if (device.isNullOrBlank() || user.isNullOrBlank() || user.length > 32) throw invalid()
        val interval = (body["interval"] as? JsonPrimitive)?.intOrNull ?: 5
        // Only a page on Hardcover's own site becomes a QR code, and only one short enough to scan from the couch.
        val page = body.string("verification_uri_complete")?.toHttpUrlOrNull()
            ?.takeIf { it.isSafeHttps() && it.host == "hardcover.app" }?.toString()?.takeIf { it.length <= 256 }
        return LinkCode(device, user, interval.coerceIn(1, 60), page)
    }

    override suspend fun poll(deviceCode: String): LinkPoll {
        val form = FormBody.Builder()
            .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
            .add("device_code", deviceCode).add("client_id", CLIENT_ID).build()
        val (status, body) = post("oauth2/token", form)
        if (status == 200) return LinkPoll.Approved(login(body, previousRefreshToken = null))
        return when (body?.string("error")) {
            "authorization_pending" -> LinkPoll.Pending
            "slow_down" -> LinkPoll.SlowDown
            "expired_token" -> LinkPoll.Expired
            "access_denied" -> LinkPoll.Denied
            else -> throw SourceFailure(SourceFailure.Kind.NETWORK, "Hardcover could not complete linking (HTTP $status). Select New code to try again.")
        }
    }

    /**
     * Exchanges `refreshToken` for a new login. Hardcover rotates refresh tokens on every use and
     * revokes the whole login when a spent one is sent again, so the caller must save the result
     * and never send `refreshToken` again. Fails with [SourceFailure.Kind.AUTHENTICATION] for an
     * HTTP 400 or 401 reply with the OAuth error `invalid_grant`, which RFC 6749 sends once the
     * token expired, was revoked, or was spent, so the reader reconnects. Other replies, such as
     * other 4xx statuses, rate limits, server errors, other OAuth errors such as `invalid_client`
     * that say nothing about the token, bodies that aren't OAuth errors, and unreachable networks
     * fail with [SourceFailure.Kind.NETWORK], [SourceFailure.Kind.TIMEOUT] for a request Hardcover
     * didn't answer in time, or [SourceFailure.Kind.INVALID_DATA] for an `error` that isn't text or
     * a token that isn't header-safe, and keep the login for the next sync. The Apple TV, iPhone,
     * and Mac apps apply the same rule.
     */
    suspend fun refresh(refreshToken: String): HardcoverLogin {
        val form = FormBody.Builder().add("grant_type", "refresh_token")
            .add("refresh_token", refreshToken).add("client_id", CLIENT_ID).build()
        val (status, body) = post("oauth2/token", form)
        if (status == 200) return login(body, refreshToken)
        if ((status == 400 || status == 401) && body?.string("error") == "invalid_grant") throw SourceFailure(SourceFailure.Kind.AUTHENTICATION, SourceFailure.REJECTED_HARDCOVER_LOGIN)
        throw SourceFailure(SourceFailure.Kind.NETWORK, "Hardcover could not renew the login (HTTP $status). Saved books remain available.")
    }

    /**
     * Asks Hardcover to end the OAuth login `refreshToken` belongs to, which also ends its access
     * token, so Hardcover's Authorized Apps page stops listing the TV. One request, never retried;
     * any reply but HTTP 200, or an unreachable network, fails with [SourceFailure.Kind.NETWORK], and
     * a request Hardcover didn't answer in time with [SourceFailure.Kind.TIMEOUT]. The Apple TV app
     * does the same.
     */
    suspend fun revoke(refreshToken: String) {
        val form = FormBody.Builder().add("token", refreshToken)
            .add("token_type_hint", "refresh_token").add("client_id", CLIENT_ID).build()
        val (status, _) = post("oauth2/revoke", form)
        if (status != 200) throw SourceFailure(SourceFailure.Kind.NETWORK, "Hardcover could not end the login (HTTP $status).")
    }

    /**
     * A token response as a login; a response without a new refresh token keeps `previousRefreshToken`,
     * as RFC 6749 allows. Hardcover issued the tokens, so one that can't go in a header is invalid data.
     */
    private fun login(body: JsonObject?, previousRefreshToken: String?): HardcoverLogin {
        val token = body?.string("access_token")?.takeIf { it.isNotBlank() }?.let(::headerSafe) ?: throw invalid()
        val refresh = body.string("refresh_token")?.takeIf { it.isNotBlank() }?.let(::headerSafe) ?: previousRefreshToken
        val lifetime = (body["expires_in"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }
        val issued = now()
        val expiresAt = lifetime?.let { issued + it.coerceAtMost(MAX_LIFETIME_SECONDS) * 1000 }
        return HardcoverLogin(token, refresh, expiresAt, issued.takeIf { expiresAt != null })
    }

    private fun headerSafe(token: String) = HardcoverClient.headerSafeToken(token) ?: throw invalid()

    private suspend fun post(path: String, form: FormBody): Pair<Int, JsonObject?> = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(base.newBuilder().addPathSegments(path).build()).post(form)
            .header("User-Agent", HARDCOVER_USER_AGENT).build()
        try {
            http.newCall(request).awaitResponse().use { response ->
                // A connection that drops while the body is read throws IOException, an unreachable network below.
                val text = response.boundedBody(64_000)
                // Replies that aren't JSON objects, such as an HTML error page, have no OAuth fields.
                val body = try { json.parseToJsonElement(text) as? JsonObject } catch (_: SerializationException) { null }
                response.code to body
            }
        } catch (failure: IOException) {
            throw HardcoverClient.unreachable(failure)
        }
    }

    /** The field's text, `null` when it is missing or JSON null; any other non-string value is a malformed reply. */
    private fun JsonObject.string(key: String): String? {
        val value = this[key] ?: return null
        if (value is JsonNull) return null
        val primitive = value as? JsonPrimitive ?: throw invalid()
        if (!primitive.isString) throw invalid()
        return primitive.content
    }
    private fun invalid() = SourceFailure(SourceFailure.Kind.INVALID_DATA, "Hardcover returned an unexpected link response. Select New code to try again.")

    companion object {
        const val CLIENT_ID = "ca996be3-0df1-4cbf-819a-e17644fbcf38"
        const val SCOPES = "read:me:content read:library read:catalog:data read:social read:users"
        /** A year; a longer `expires_in` is treated as this, so an implausible value cannot postpone renewal indefinitely. */
        private const val MAX_LIFETIME_SECONDS = 365L * 24 * 60 * 60
    }
}
