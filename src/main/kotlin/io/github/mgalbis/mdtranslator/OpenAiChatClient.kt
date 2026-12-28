package io.github.mgalbis.mdtranslator

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

data class EndpointConfig(val baseUrl: String, val apiKey: String, val model: String)

/** The model stopped before finishing, so its text must be neither shown as a translation nor cached. */
class IncompleteResponseException(reason: String) : RuntimeException("Incomplete response: $reason")

/** Parses [resp] with [extract]; any unexpected shape becomes an error that quotes the response. */
internal fun <T : Any> parseResponse(resp: String, extract: (JsonElement) -> T?): T {
    val result = runCatching { extract(JsonParser.parseString(resp)) }
    val failure = result.exceptionOrNull()
    if (failure is IncompleteResponseException) throw failure
    return result.getOrNull() ?: throw unexpected(resp, failure)
}

private fun unexpected(resp: String, cause: Throwable? = null) =
    RuntimeException("Unexpected response: ${resp.take(500)}", cause)

private fun JsonObject.stringOrNull(name: String) = get(name)?.takeUnless { it.isJsonNull }?.asString

private fun msg(role: String, content: String) =
    JsonObject().apply { addProperty("role", role); addProperty("content", content) }

/** Any OpenAI-compatible `/chat/completions` endpoint (OpenAI, Azure OpenAI, Ollama, LM Studio, OpenRouter...). */
class OpenAiChatClient(private val cfg: EndpointConfig, private val http: HttpSupport = HttpSupport()) : ChatClient {
    fun endpoint(): String {
        val b = cfg.baseUrl.trim().trimEnd('/')
        return if (b.endsWith("/chat/completions")) b else "$b/chat/completions"
    }

    override fun complete(system: String, user: String, cancel: CancelToken): String {
        require(cfg.baseUrl.isNotBlank()) { "Base URL is not configured (Settings | Tools | MD Translator)." }
        require(cfg.model.isNotBlank()) { "Model is not configured (Settings | Tools | MD Translator)." }
        val body = JsonObject().apply {
            addProperty("model", cfg.model)
            add("messages", JsonArray().apply { add(msg("system", system)); add(msg("user", user)) })
        }
        val headers = if (cfg.apiKey.isNotBlank()) mapOf("Authorization" to "Bearer ${cfg.apiKey}") else emptyMap()
        val resp = http.postJson(endpoint(), headers, body.toString(), cancel)
        return parseResponse(resp) { json ->
            val choice = json.asJsonObject.getAsJsonArray("choices")?.firstOrNull()?.asJsonObject
            val reason = choice?.stringOrNull("finish_reason")
            if (reason == "length" || reason == "content_filter") throw IncompleteResponseException(reason)
            choice?.getAsJsonObject("message")?.stringOrNull("content")
        }
    }
}

/** Anthropic Messages API (Claude). */
class AnthropicChatClient(
    private val baseUrl: String, private val apiKey: String, private val model: String,
    private val http: HttpSupport = HttpSupport(),
) : ChatClient {
    fun endpoint(): String {
        val b = baseUrl.trim().trimEnd('/')
        return if (b.endsWith("/v1/messages")) b else "$b/v1/messages"
    }

    override fun complete(system: String, user: String, cancel: CancelToken): String {
        val body = JsonObject().apply {
            addProperty("model", model)
            addProperty("max_tokens", 8192)
            addProperty("system", system)
            add("messages", JsonArray().apply { add(msg("user", user)) })
        }
        val resp = http.postJson(
            endpoint(),
            mapOf("x-api-key" to apiKey, "anthropic-version" to "2023-06-01"),
            body.toString(), cancel,
        )
        return parseResponse(resp) { json ->
            val root = json.asJsonObject
            val reason = root.stringOrNull("stop_reason")
            if (reason in INCOMPLETE) throw IncompleteResponseException(reason!!)
            root.getAsJsonArray("content")
                ?.mapNotNull { it.asJsonObject.takeIf { b -> b.stringOrNull("type") == "text" }?.stringOrNull("text") }
                ?.joinToString("")?.ifEmpty { null }
        }
    }

    private companion object {
        val INCOMPLETE = setOf("max_tokens", "model_context_window_exceeded", "refusal")
    }
}

/** Google Gemini `generateContent` API. */
class GeminiChatClient(
    private val baseUrl: String, private val apiKey: String, private val model: String,
    private val http: HttpSupport = HttpSupport(),
) : ChatClient {
    fun endpoint() = "${baseUrl.trim().trimEnd('/')}/v1beta/models/${model.trim()}:generateContent"

    override fun complete(system: String, user: String, cancel: CancelToken): String {
        fun parts(t: String) = JsonObject().apply {
            add("parts", JsonArray().apply { add(JsonObject().apply { addProperty("text", t) }) })
        }
        val body = JsonObject().apply {
            add("system_instruction", parts(system))
            add("contents", JsonArray().apply { add(parts(user).apply { addProperty("role", "user") }) })
        }
        val resp = http.postJson(endpoint(), mapOf("x-goog-api-key" to apiKey), body.toString(), cancel)
        return parseResponse(resp) { json ->
            val candidate = json.asJsonObject.getAsJsonArray("candidates")?.firstOrNull()?.asJsonObject
            val reason = candidate?.stringOrNull("finishReason")
            if (reason != null && reason != "STOP") throw IncompleteResponseException(reason)
            candidate?.getAsJsonObject("content")?.getAsJsonArray("parts")
                ?.mapNotNull { it.asJsonObject.stringOrNull("text") }?.joinToString("")?.ifEmpty { null }
        }
    }
}
