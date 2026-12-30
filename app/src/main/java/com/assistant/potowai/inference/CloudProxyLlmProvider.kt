package com.assistant.potowai.inference

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

/**
 * Hybrid cloud proxy provider: OpenAI-compatible HTTPS endpoint
 * `POST {baseUrl}/v1/chat/completions` operated by the user.
 *
 * No provider API key is stored in the app — only an optional device Bearer
 * token read from Settings per request. Sends `X-PotowAI-Tier` derived from
 * the request model hint so the proxy can select the backing model tier.
 */
class CloudProxyLlmProvider(
    private val baseUrlProvider: () -> String,
    private val deviceTokenProvider: () -> String = { "" },
    override val providerName: String = "cloud-proxy",
    private val client: OkHttpClient = defaultClient(),
) : LlmProvider {

    override suspend fun chat(request: LlmRequest): LlmResponse = withContext(Dispatchers.IO) {
        val base = normalizeBase(baseUrlProvider())
        val payload = LocalHttpLlmProvider.buildChatPayload(
            request = request,
            model = request.model?.takeIf { it.isNotBlank() },
            maxTemperature = 1.0,
        )

        val builder = Request.Builder()
            .url("$base/chat/completions")
            .header("Content-Type", "application/json")
            .header("X-PotowAI-Tier", tierHeader(request.model))
            .post(payload.toString().toRequestBody(JSON_MEDIA))

        val token = deviceTokenProvider().trim()
        if (token.isNotEmpty()) {
            builder.header("Authorization", "Bearer $token")
        }

        val raw: String = try {
            client.newCall(builder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val label = when {
                        resp.code == 429 -> "rate limited (HTTP 429)"
                        resp.code in 500..599 -> "server error (HTTP ${resp.code})"
                        else -> "HTTP ${resp.code}"
                    }
                    throw LlmUnavailableException(
                        "Cloud proxy at $base returned $label: ${body.take(300)}"
                    )
                }
                body
            }
        } catch (e: LlmUnavailableException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw LlmUnavailableException(
                "Cloud proxy at $base timed out (${e.message})", e
            )
        } catch (e: IOException) {
            throw LlmUnavailableException(
                "Cannot reach cloud proxy at $base (${e.message})", e
            )
        }

        LocalHttpLlmProvider.parseChatResponse(raw, providerName)
    }

    override suspend fun healthCheck(): Boolean = withContext(Dispatchers.IO) {
        val rawBase = baseUrlProvider().trim()
        if (rawBase.isBlank()) return@withContext false
        runCatching {
            val base = normalizeBase(rawBase)
            val builder = Request.Builder().url("$base/models").get()
            val token = deviceTokenProvider().trim()
            if (token.isNotEmpty()) {
                builder.header("Authorization", "Bearer $token")
            }
            client.newCall(builder.build()).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()

        /**
         * Normalize to `https://.../v1`. Accepts `https://host`,
         * `https://host/v1`, `https://host/v1/`, or `.../chat/completions`.
         */
        fun normalizeBase(raw: String): String {
            var b = raw.trim().trimEnd('/')
            if (b.isEmpty()) {
                throw LlmUnavailableException("Cloud proxy URL is not configured.")
            }
            if (b.endsWith("/chat/completions")) b = b.removeSuffix("/chat/completions")
            if (!b.endsWith("/v1")) b = "$b/v1"
            if (!b.startsWith("https://", ignoreCase = true)) {
                throw LlmUnavailableException("Cloud proxy URL must use HTTPS: $b")
            }
            return b
        }

        fun tierHeader(modelHint: String?): String {
            val hint = modelHint?.trim()?.lowercase().orEmpty()
            return when {
                hint.contains("complex") || hint.contains("heavy") || hint.contains("deep") -> "complex"
                hint.contains("fast") || hint.contains("light") || hint.contains("small") -> "fast"
                hint.isNotEmpty() -> hint
                else -> "fast"
            }
        }
    }
}
