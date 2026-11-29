package io.github.justinmarxgit.wiretrack.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A refusal from the server: [code] is stable for the app, [message] is written for people. */
class ApiException(val status: Int, val code: String, message: String) : Exception(message)

/** The server couldn't be reached at all. */
class OfflineException(cause: Throwable) : Exception("Can't reach the server. Check your connection.", cause)

class Api(private val session: Session) {
    val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val jsonType = "application/json".toMediaType()
    private val refreshLock = Any()

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .addInterceptor(::authorize)
        .build()

    // Adds the access token; on "expired" swaps the refresh token for new ones and tries once more
    private fun authorize(chain: Interceptor.Chain): Response {
        val original = chain.request()
        if (original.header("X-No-Auth") != null) {
            return chain.proceed(original.newBuilder().removeHeader("X-No-Auth").build())
        }
        val token = session.accessToken ?: return chain.proceed(original)
        val response = chain.proceed(original.withToken(token))
        if (response.code != 401) return response
        val error = errorCode(response.peekBody(4096).string())
        if (error.first != "token_expired") {
            if (error.first == "device_revoked") session.signOut(reasonFor(error.first), wipe = error.second)
            return response
        }
        val fresh = synchronized(refreshLock) {
            // Another request may have refreshed while this one waited
            session.accessToken.takeIf { it != token } ?: refreshTokens(chain)
        } ?: return response
        response.close()
        return chain.proceed(original.withToken(fresh))
    }

    private fun refreshTokens(chain: Interceptor.Chain): String? {
        val refresh = session.refreshToken ?: return null
        val body = buildJsonObject { put("refresh_token", refresh) }.toString().toRequestBody(jsonType)
        val request = Request.Builder().url(url("/api/auth/refresh")).post(body).build()
        chain.proceed(request).use { r ->
            val text = r.body.string()
            if (!r.isSuccessful) {
                if (r.code == 401) {
                    val error = errorCode(text)
                    session.signOut(reasonFor(error.first), wipe = error.second)
                }
                return null
            }
            val result = json.decodeFromString<LoginResult>(text)
            session.tokensRefreshed(result.accessToken!!, result.refreshToken!!, result.restrictions)
            return result.accessToken
        }
    }

    private fun reasonFor(code: String?) = when (code) {
        "device_revoked" -> "This phone was signed out of WireTrack."
        "invalid_token" -> "Please sign in again."
        else -> null
    }

    private fun errorCode(body: String): Pair<String?, Boolean> = try {
        val o = json.parseToJsonElement(body).jsonObject
        o["error"]?.jsonPrimitive?.contentOrNull to (o["wipe"]?.jsonPrimitive?.booleanOrNull ?: false)
    } catch (e: Exception) {
        null to false
    }

    private fun Request.withToken(token: String) = newBuilder().header("Authorization", "Bearer $token").build()

    fun url(path: String, base: String? = null): String =
        (base ?: session.serverUrl ?: throw IllegalStateException("No server set")).trimEnd('/') + path

    suspend fun call(method: String, path: String, body: JsonElement? = null, base: String? = null,
                     auth: Boolean = true): String = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(url(path, base)).header("Accept", "application/json")
        if (!auth) builder.header("X-No-Auth", "1")
        val payload = body?.toString()?.toRequestBody(jsonType)
        builder.method(method, payload ?: if (method in setOf("POST", "PUT", "PATCH")) "{}".toRequestBody(jsonType) else null)
        try {
            client.newCall(builder.build()).execute().use { r ->
                val text = r.body.string()
                if (!r.isSuccessful) {
                    val o = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                    throw ApiException(
                        r.code,
                        o?.get("error")?.jsonPrimitive?.contentOrNull ?: "http_${r.code}",
                        o?.get("message")?.jsonPrimitive?.contentOrNull ?: "The server answered ${r.code}.",
                    )
                }
                text
            }
        } catch (e: IOException) {
            throw OfflineException(e)
        }
    }

    suspend inline fun <reified T> get(path: String, base: String? = null, auth: Boolean = true): T =
        json.decodeFromString(call("GET", path, base = base, auth = auth))

    suspend inline fun <reified T> send(method: String, path: String, body: JsonObject = JsonObject(emptyMap()),
                                        auth: Boolean = true): T =
        json.decodeFromString(call(method, path, body, auth = auth))

    // Endpoints ----------------------------------------------------------------------------

    suspend fun status(base: String) = get<ServerStatus>("/api/status", base = base, auth = false)
    suspend fun options() = get<SignInOptions>("/api/auth/options", auth = false)

    suspend fun login(username: String, password: String, device: String) = send<LoginResult>(
        "POST", "/api/auth/login", buildJsonObject {
            put("username", username); put("password", password); put("device_name", device); put("platform", "android")
        }, auth = false)

    suspend fun loginMfa(challenge: String, code: String, recovery: Boolean) = send<LoginResult>(
        "POST", "/api/auth/login/mfa", buildJsonObject {
            put("challenge", challenge); put(if (recovery) "recovery_code" else "code", code)
        }, auth = false)

    suspend fun exchange(code: String, verifier: String) = send<LoginResult>(
        "POST", "/api/auth/oidc/exchange", buildJsonObject { put("code", code); put("code_verifier", verifier) },
        auth = false)

    suspend fun logout() = runCatching { call("POST", "/api/auth/logout") }

    suspend fun me() = get<Me>("/api/me")

    suspend fun changePassword(current: String, new: String) = send<Restrictions>(
        "POST", "/api/me/password", buildJsonObject { put("current", current); put("new", new) })

    suspend fun totpSetup() = send<TotpSetup>("POST", "/api/me/2fa/setup")
    suspend fun totpEnable(code: String) = send<RecoveryCodes>("POST", "/api/me/2fa/enable",
        buildJsonObject { put("code", code) })

    suspend fun devices() = get<List<DeviceInfo>>("/api/me/devices")
    suspend fun signOutDevice(id: String) = call("DELETE", "/api/me/devices/$id")

    suspend fun users() = get<List<UserInfo>>("/api/users")
    suspend fun roles() = get<List<RoleInfo>>("/api/roles")
    suspend fun createUser(username: String, displayName: String, email: String, roleId: String) = send<UserInfo>(
        "POST", "/api/users", buildJsonObject {
            put("username", username); put("display_name", displayName)
            if (email.isNotBlank()) put("email", email)
            put("role_id", roleId)
        })
    suspend fun updateUser(id: String, body: JsonObject) = send<UserInfo>("PATCH", "/api/users/$id", body)
    suspend fun resetPassword(id: String) = send<TempPassword>("POST", "/api/users/$id/reset-password")
}

/** A plain-language line for any error. */
fun Throwable.friendly(): String = message ?: "Something went wrong."

