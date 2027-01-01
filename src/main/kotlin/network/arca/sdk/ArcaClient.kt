package network.arca.sdk

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.serializer
import network.arca.sdk.internal.ApiResponse
import network.arca.sdk.internal.arcaJson
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Why the client is asking for a fresh credential:
 * - [UNAUTHORIZED] — HTTP 401: the credential is invalid or expired.
 * - [FORBIDDEN] — HTTP 403 `FORBIDDEN` / `REALM_SCOPE_MISMATCH`: the
 *   credential is still valid but its scope no longer covers the request
 *   (e.g. the app switched signed-in users, so the provider would now mint
 *   a token for a different identity).
 */
public enum class AuthRefreshTrigger { UNAUTHORIZED, FORBIDDEN }

/**
 * Low-level HTTP client for the Arca API, built on OkHttp + coroutines.
 *
 * Handles bearer-token injection, the standard `{ success, data, error }`
 * envelope, and a single auth-refresh retry (on `401`, and on `403`
 * `FORBIDDEN` / `REALM_SCOPE_MISMATCH`) that refreshes the token via
 * [onUnauthorized].
 *
 * A read answered `502`, `503` or `504` is repeated, at most twice. A mutation
 * is sent once, because the first one may have been carried out although its
 * answer was lost. The SDK's own methods repeat one only when it carries an
 * operation path, by which the server recognises it, and only when the answer
 * has no error code.
 *
 * All methods are `suspend` and cancellation-aware; concurrent calls run in
 * parallel.
 */
public class ArcaClient(
    token: String,
    baseUrl: String,
    private val httpClient: OkHttpClient,
    private val onUnauthorized: (suspend (AuthRefreshTrigger) -> String)? = null,
    private val onAuthError: ((Throwable) -> Unit)? = null,
    private val logger: ArcaLogger = ArcaLogger.disabled,
) {
    @Volatile
    private var currentToken: String = token

    private val apiBase: HttpUrl =
        baseUrl.trimEnd('/').toHttpUrl().newBuilder().addPathSegments("api/v1").build()

    /** Update the bearer token (e.g., after a token refresh). */
    public fun updateToken(newToken: String) {
        currentToken = newToken
    }

    // MARK: - Public HTTP methods

    public suspend inline fun <reified T> get(path: String, query: Map<String, String>? = null): T =
        requestTyped("GET", path, query, null, serializer())

    public suspend inline fun <reified T> post(
        path: String,
        query: Map<String, String>? = null,
        body: JsonElement? = null,
    ): T = requestTyped("POST", path, query, body, serializer())

    /**
     * [post] for a body that carries [operationPath]: the server answers a
     * second one with the operation of the first. Without a path it is sent once.
     */
    internal suspend inline fun <reified T> post(path: String, body: JsonElement, operationPath: String?): T =
        requestWithAuthRetry("POST", path, null, body, serializer(), RepeatRule.forOperationPath(operationPath))

    /**
     * One transmission: a gateway failure is not resent. An unknown answer is
     * recovered by reading state, never by an automatic replay.
     */
    internal suspend inline fun <reified T> postOnce(
        path: String,
        query: Map<String, String>? = null,
        body: JsonElement? = null,
    ): T = postOnceTyped(path, query, body, serializer())

    @PublishedApi
    internal suspend fun <T> postOnceTyped(path: String, query: Map<String, String>?, body: JsonElement?, deserializer: KSerializer<T>): T {
        currentCoroutineContext().ensureActive()
        return requestWithRetry("POST", path, query, body, deserializer, RepeatRule.NEVER)
    }

    public suspend inline fun <reified T> patch(
        path: String,
        query: Map<String, String>? = null,
        body: JsonElement? = null,
    ): T = requestTyped("PATCH", path, query, body, serializer())

    /** [patch] for a body that carries [operationPath], as the [post] above. */
    internal suspend inline fun <reified T> patch(path: String, body: JsonElement, operationPath: String?): T =
        requestWithAuthRetry("PATCH", path, null, body, serializer(), RepeatRule.forOperationPath(operationPath))

    public suspend inline fun <reified T> put(
        path: String,
        query: Map<String, String>? = null,
        body: JsonElement? = null,
    ): T = requestTyped("PUT", path, query, body, serializer())

    public suspend inline fun <reified T> delete(path: String, query: Map<String, String>? = null): T =
        requestTyped("DELETE", path, query, null, serializer())

    /** [delete] for a query that carries [operationPath], as the [post] above. */
    internal suspend inline fun <reified T> delete(path: String, query: Map<String, String>, operationPath: String?): T =
        requestWithAuthRetry("DELETE", path, query, null, serializer(), RepeatRule.forOperationPath(operationPath))

    // MARK: - Auth retry wrapper

    /** A read may be repeated; anything else is sent once. */
    @PublishedApi
    internal suspend fun <T> requestTyped(
        method: String,
        path: String,
        query: Map<String, String>?,
        body: JsonElement?,
        deserializer: KSerializer<T>,
    ): T = requestWithAuthRetry(
        method, path, query, body, deserializer, if (method == "GET") RepeatRule.ALWAYS else RepeatRule.NEVER,
    )

    internal suspend fun <T> requestWithAuthRetry(
        method: String,
        path: String,
        query: Map<String, String>?,
        body: JsonElement?,
        deserializer: KSerializer<T>,
        repeating: RepeatRule,
    ): T {
        try {
            return requestWithRetry(method, path, query, body, deserializer, repeating)
        } catch (e: ArcaException.Unauthorized) {
            val refresh = onUnauthorized
            if (refresh == null) {
                onAuthError?.invoke(e)
                throw e
            }
            return refreshAndRetry(AuthRefreshTrigger.UNAUTHORIZED, refresh, method, path, query, body, deserializer, repeating)
        } catch (e: ArcaException.Forbidden) {
            // A 403 on a provider-backed client can mean the cached token is
            // valid but scoped to a different identity than the provider
            // would now mint for (e.g. the app switched signed-in users).
            // Refresh once and retry. Without a provider this is a plain
            // permission denial: rethrow without emitting onAuthError.
            val refresh = onUnauthorized ?: throw e
            return refreshAndRetry(AuthRefreshTrigger.FORBIDDEN, refresh, method, path, query, body, deserializer, repeating)
        }
    }

    private suspend fun <T> refreshAndRetry(
        trigger: AuthRefreshTrigger,
        refresh: suspend (AuthRefreshTrigger) -> String,
        method: String,
        path: String,
        query: Map<String, String>?,
        body: JsonElement?,
        deserializer: KSerializer<T>,
        repeating: RepeatRule,
    ): T {
        val status = if (trigger == AuthRefreshTrigger.FORBIDDEN) "403" else "401"
        logger.notice("auth", metadata = mapOf("httpMethod" to method, "path" to path)) {
            "$status received, refreshing token and retrying"
        }
        try {
            currentToken = refresh(trigger)
            return requestWithRetry(method, path, query, body, deserializer, repeating)
        } catch (refreshError: Throwable) {
            logger.error("auth", refreshError, mapOf("httpMethod" to method, "path" to path)) {
                "token refresh failed after $status"
            }
            onAuthError?.invoke(refreshError)
            throw refreshError
        }
    }

    // MARK: - Retry logic

    /** Whether a request answered 502, 503 or 504 is sent again. */
    internal enum class RepeatRule {
        /** A read: it changes nothing. */
        ALWAYS,

        /**
         * A mutation with an operation path. An answer with an error code is
         * the server's own and stands; one without comes from something
         * between the client and the server.
         */
        UNLESS_CODED,

        /** Any other mutation: a second one may be carried out a second time. */
        NEVER,
        ;

        fun allows(failure: TransientHttpException): Boolean = when (this) {
            ALWAYS -> true
            UNLESS_CODED -> !failure.coded
            NEVER -> false
        }

        companion object {
            fun forOperationPath(path: String?): RepeatRule = if (path.isNullOrEmpty()) NEVER else UNLESS_CODED
        }
    }

    private suspend fun <T> requestWithRetry(
        method: String,
        path: String,
        query: Map<String, String>?,
        body: JsonElement?,
        deserializer: KSerializer<T>,
        repeating: RepeatRule,
    ): T {
        var lastError: Throwable? = null
        for (attempt in 0..MAX_RETRIES) {
            currentCoroutineContext().ensureActive()
            try {
                return requestOnce(method, path, query, body, deserializer, repeating)
            } catch (e: TransientHttpException) {
                lastError = e.underlying
                if (attempt == MAX_RETRIES || !repeating.allows(e)) throw e.underlying
                logger.warning(
                    "network",
                    e.underlying,
                    mapOf(
                        "httpMethod" to method,
                        "path" to path,
                        "attempt" to (attempt + 1).toString(),
                        "maxRetries" to MAX_RETRIES.toString(),
                    ),
                ) { "transient failure, retrying" }
                delay(RETRY_DELAY_MS)
            }
        }
        throw lastError ?: IllegalStateException("retry loop exited without result")
    }

    // MARK: - Single request

    /**
     * OkHttp sends a request again by itself when a kept connection ends
     * before the answer. A one-shot body forbids that once the request is on
     * its way; another address of the host is still tried when no connection
     * could be made.
     */
    private class SentOnce(private val body: RequestBody) : RequestBody() {
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
        override fun isOneShot() = true
    }

    private suspend fun <T> requestOnce(
        method: String,
        path: String,
        query: Map<String, String>?,
        body: JsonElement?,
        deserializer: KSerializer<T>,
        repeating: RepeatRule,
    ): T {
        val url = buildUrl(path, query)
        val jsonBody = body?.toString()?.toRequestBody(JSON_MEDIA_TYPE)
        val requestBody = if (repeating == RepeatRule.NEVER) SentOnce(jsonBody ?: EMPTY_BODY) else jsonBody
        val request = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer $currentToken")
            .header(CLIENT_CAPABILITIES_HEADER, ADVERTISED_CAPABILITIES.joinToString(","))
            .method(method, requestBody)
            .build()

        logger.debug("network", metadata = mapOf("httpMethod" to method, "path" to path)) { "request" }

        val response: Response = try {
            withContext(Dispatchers.IO) { httpClient.newCall(request).await() }
        } catch (e: IOException) {
            logger.warning("network", e, mapOf("httpMethod" to method, "path" to path)) { "network failure" }
            throw ArcaException.Network(e)
        }

        val statusCode = response.code
        val bodyString = response.use { it.body?.string() ?: "" }

        logger.debug(
            "network",
            metadata = mapOf("httpMethod" to method, "path" to path, "statusCode" to statusCode.toString()),
        ) { "response" }

        try {
            return unwrap(bodyString, statusCode, method, path, deserializer)
        } catch (e: ArcaException) {
            val coded = statusCode in TRANSIENT_STATUSES && carriesErrorCode(bodyString)
            val failure = when {
                e is ArcaException.NonJsonResponse -> ArcaException.NonJsonResponse(e.statusCode, "[$method $path] ${e.body}")
                // Not Arca's envelope: the status says more than the decoder.
                statusCode in TRANSIENT_STATUSES && !coded ->
                    ArcaException.Unknown("HTTP_$statusCode", "Request failed with status $statusCode", null)
                else -> e
            }
            throw if (statusCode in TRANSIENT_STATUSES) TransientHttpException(failure, coded) else failure
        }
    }

    private fun carriesErrorCode(bodyString: String): Boolean =
        runCatching { arcaJson.decodeFromString(ApiResponse.serializer(JsonElement.serializer()), bodyString) }
            .getOrNull()?.error != null

    // MARK: - Response unwrapping

    private fun <T> unwrap(
        bodyString: String,
        statusCode: Int,
        method: String,
        path: String,
        deserializer: KSerializer<T>,
    ): T {
        val envelope: ApiResponse<T> = try {
            arcaJson.decodeFromString(ApiResponse.serializer(deserializer), bodyString)
        } catch (e: SerializationException) {
            throw nonJsonOrDecoding(bodyString, statusCode, method, path, e)
        } catch (e: IllegalArgumentException) {
            throw nonJsonOrDecoding(bodyString, statusCode, method, path, e)
        }

        if (!envelope.success || envelope.data == null) {
            if (statusCode == 401) {
                throw ArcaException.Unauthorized(
                    envelope.error?.message ?: "Invalid or expired authentication",
                    envelope.error?.errorId,
                )
            }
            val error = envelope.error
            if (error != null) {
                val mapped = mapApiError(error.code, error.message, error.errorId, error.details)
                logger.warning(
                    "network",
                    mapped,
                    mapOf(
                        "httpMethod" to method,
                        "path" to path,
                        "statusCode" to statusCode.toString(),
                        "code" to error.code,
                        "errorId" to (error.errorId ?: ""),
                    ),
                ) { "API error" }
                throw mapped
            }
            logger.warning(
                "network",
                metadata = mapOf("httpMethod" to method, "path" to path, "statusCode" to statusCode.toString()),
            ) { "request failed with no error envelope" }
            throw ArcaException.Unknown("UNKNOWN", "Request failed with status $statusCode", null)
        }

        return envelope.data
    }

    private fun nonJsonOrDecoding(
        bodyString: String,
        statusCode: Int,
        method: String,
        path: String,
        cause: Throwable,
    ): ArcaException {
        val trimmed = bodyString.trimStart()
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            logger.error(
                "network",
                cause,
                mapOf("httpMethod" to method, "path" to path, "statusCode" to statusCode.toString()),
            ) { "response decode failed" }
            return ArcaException.Decoding(cause)
        }
        val preview = bodyString.take(200).ifEmpty { "<binary>" }
        logger.error(
            "network",
            metadata = mapOf(
                "httpMethod" to method,
                "path" to path,
                "statusCode" to statusCode.toString(),
                "bodyPreview" to preview,
            ),
        ) { "non-JSON response" }
        return ArcaException.NonJsonResponse(statusCode, preview)
    }

    private fun buildUrl(path: String, query: Map<String, String>?): HttpUrl =
        apiBase.newBuilder()
            .addPathSegments(path.trimStart('/'))
            .apply { query?.forEach { (k, v) -> addQueryParameter(k, v) } }
            .build()

    // MARK: - Server-sent events

    /**
     * Client for long-lived `text/event-stream` responses: the read timeout
     * covers several missed 20 s heartbeats and there is no call timeout,
     * the way the WebSocket client is configured.
     */
    private val streamClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .readTimeout(STREAM_IDLE_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            .callTimeout(0, java.util.concurrent.TimeUnit.MILLISECONDS)
            .build()
    }

    /**
     * An authorised GET for a `text/event-stream` endpoint. [lastEventId] is
     * sent as `Last-Event-ID` so the server resumes the stream.
     */
    internal fun streamRequest(path: String, query: Map<String, String>?, lastEventId: String?): Request =
        Request.Builder()
            .url(buildUrl(path, query))
            .header("Accept", "text/event-stream")
            .header("Cache-Control", "no-cache")
            .header("Authorization", "Bearer $currentToken")
            .header(CLIENT_CAPABILITIES_HEADER, ADVERTISED_CAPABILITIES.joinToString(","))
            .apply { if (lastEventId != null) header("Last-Event-ID", lastEventId) }
            .get()
            .build()

    /** Open a stream connection. The caller owns the [Call] and its response body. */
    internal fun newStreamCall(request: Request): Call = streamClient.newCall(request)

    /**
     * The exception a refused stream connection carries: the API envelope
     * mapped exactly as the REST path maps it, or the raw status.
     */
    internal fun streamRefusal(body: String, statusCode: Int): ArcaException {
        val envelope = runCatching { arcaJson.decodeFromString(ApiResponse.serializer(JsonElement.serializer()), body) }.getOrNull()
        val error = envelope?.error
        if (error != null) {
            if (statusCode == 401) return ArcaException.Unauthorized(error.message, error.errorId)
            return mapApiError(error.code, error.message, error.errorId, error.details)
        }
        if (statusCode == 401) return ArcaException.Unauthorized("Invalid or expired authentication", null)
        return ArcaException.Unknown("HTTP_$statusCode", "Stream refused with status $statusCode", null)
    }

    /** Whether a refresh hook is configured, so a stream can retry a 401/403 once. */
    internal val canRefreshToken: Boolean get() = onUnauthorized != null

    /**
     * Ask the provider for a fresh credential and install it. Throws what
     * the provider throws; also reports it through [onAuthError].
     */
    internal suspend fun refreshToken(trigger: AuthRefreshTrigger) {
        val refresh = onUnauthorized ?: throw ArcaException.Unauthorized("No token provider configured", null)
        try {
            currentToken = refresh(trigger)
        } catch (e: Throwable) {
            onAuthError?.invoke(e)
            throw e
        }
    }

    public companion object {
        /** HTTP header carrying the SDK's advertised capabilities (comma-separated). */
        public const val CLIENT_CAPABILITIES_HEADER: String = "X-Arca-Client-Capabilities"

        /**
         * Capabilities this SDK advertises to the server over REST and the WS `auth` message.
         *
         * `open-operation-states` says this SDK decodes an operation in any state,
         * including ones it has no constant for ([network.arca.sdk.models.OperationState.UNKNOWN]).
         * To a client that advertises capabilities without it, the server reports a
         * `pending_review` operation as `pending`, because SDK versions before it failed to
         * decode the whole response.
         */
        public val ADVERTISED_CAPABILITIES: List<String> =
            listOf("server-authoritative-pricing", "open-operation-states")

        private val TRANSIENT_STATUSES: Set<Int> = setOf(502, 503, 504)
        private const val MAX_RETRIES = 2
        private const val RETRY_DELAY_MS = 1_000L
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
        private val EMPTY_BODY = ByteArray(0).toRequestBody()

        /**
         * Maximum silence on a server-sent-event stream before it is treated
         * as dead and reconnected: the Wallet Account stream heartbeats every
         * 20 s, so this is three missed heartbeats.
         */
        public const val STREAM_IDLE_MS: Long = 75_000L
    }
}

/**
 * An answer with HTTP status 502, 503 or 504. Never thrown to the caller, who
 * gets [underlying]: the error the answer stands for, with its code when it has
 * one. [coded] tells whether the answer is the server's own, with an error code.
 */
internal class TransientHttpException(val underlying: ArcaException, val coded: Boolean) : Exception(underlying)

/** Bridges an OkHttp [Call] to a cancellation-aware suspend function. */
internal suspend fun Call.await(): Response = suspendCancellableCoroutine { cont: CancellableContinuation<Response> ->
    cont.invokeOnCancellation { runCatching { cancel() } }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            cont.resume(response)
        }
    })
}
