package io.github.mgalbis.mdtranslator

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

data class EndpointConfig(val baseUrl: String, val apiKey: String, val model: String)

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
        val content = JsonParser.parseString(resp).asJsonObject
            .getAsJsonArray("choices")?.firstOrNull()?.asJsonObject
            ?.getAsJsonObject("message")?.get("content")
        if (content == null || content.isJsonNull) throw RuntimeException("Unexpected response: ${resp.take(500)}")
        return content.asString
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
        val text = JsonParser.parseString(resp).asJsonObject.getAsJsonArray("content")
            ?.mapNotNull { it.asJsonObject.takeIf { b -> b.get("type")?.asString == "text" }?.get("text")?.asString }
            ?.joinToString("")
        if (text.isNullOrEmpty()) throw RuntimeException("Unexpected response: ${resp.take(500)}")
        return text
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
        val text = JsonParser.parseString(resp).asJsonObject.getAsJsonArray("candidates")
            ?.firstOrNull()?.asJsonObject?.getAsJsonObject("content")?.getAsJsonArray("parts")
            ?.mapNotNull { it.asJsonObject.get("text")?.asString }?.joinToString("")
        if (text.isNullOrEmpty()) throw RuntimeException("Gemini returned no text: ${resp.take(500)}")
        return text
    }
}
