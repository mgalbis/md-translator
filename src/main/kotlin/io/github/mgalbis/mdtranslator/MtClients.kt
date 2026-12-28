package io.github.mgalbis.mdtranslator

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.net.URLEncoder

/** Optional help for an engine: surrounding [context] and the [source] language of the document. */
data class Hints(val context: String = "", val source: String? = null)

/** Translations plus the [source] language the engine detected, if it said. */
class Detected(val translations: List<String>, val source: String?)

/** Classic machine-translation API: translates a batch of HTML fragments. */
interface MtClient {
    val maxBatch: Int
    fun translate(htmlTexts: List<String>, lang: String, cancel: CancelToken): List<String>

    /** Engines that have no use for [hints] ignore them. */
    fun translate(htmlTexts: List<String>, lang: String, cancel: CancelToken, hints: Hints): List<String> =
        translate(htmlTexts, lang, cancel)

    /** Whether [translateDetecting] is supported. */
    val detectsSource: Boolean get() = false

    /** Translates without stating a source language and reports the one detected for the first text. */
    fun translateDetecting(htmlTexts: List<String>, lang: String, cancel: CancelToken, context: String): Detected =
        Detected(translate(htmlTexts, lang, cancel), null)
}

private fun strings(list: List<String>) = JsonArray().apply { list.forEach { add(it) } }

/** Google Cloud Translation v2 (Basic). */
class GoogleTranslateClient(
    private val baseUrl: String, private val apiKey: String, private val http: HttpSupport = HttpSupport(),
) : MtClient {
    override val maxBatch = 100
    override fun translate(htmlTexts: List<String>, lang: String, cancel: CancelToken): List<String> {
        val body = JsonObject().apply {
            add("q", strings(htmlTexts)); addProperty("target", lang); addProperty("format", "html")
        }
        val resp = http.postJson("${baseUrl.trim().trimEnd('/')}/language/translate/v2",
            mapOf("X-goog-api-key" to apiKey), body.toString(), cancel)
        return parseResponse(resp) { json ->
            json.asJsonObject.getAsJsonObject("data").getAsJsonArray("translations")
                .map { it.asJsonObject.get("translatedText").asString }
        }
    }
}

/** DeepL API (Free keys end in ":fx" and use the api-free host). */
class DeepLClient(
    private val apiKey: String, private val http: HttpSupport = HttpSupport(),
    /** Overrides the host that is otherwise chosen from the key; used to test against a fake server. */
    private val baseUrl: String? = null,
) : MtClient {
    override val maxBatch = 50
    fun endpoint(): String {
        val host = baseUrl?.trim()?.trimEnd('/')
            ?: if (apiKey.trim().endsWith(":fx")) "https://api-free.deepl.com" else "https://api.deepl.com"
        return "$host/v2/translate"
    }

    override val detectsSource = true

    override fun translateDetecting(htmlTexts: List<String>, lang: String, cancel: CancelToken, context: String): Detected {
        val resp = send(htmlTexts, lang, cancel, Hints(context))
        return parseResponse(resp) { json ->
            val items = json.asJsonObject.getAsJsonArray("translations").map { it.asJsonObject }
            val source = items[0].get("detected_source_language")?.asString
            Detected(items.map { it.get("text").asString }, source?.ifBlank { null })
        }
    }

    override fun translate(htmlTexts: List<String>, lang: String, cancel: CancelToken) =
        translate(htmlTexts, lang, cancel, Hints())

    override fun translate(htmlTexts: List<String>, lang: String, cancel: CancelToken, hints: Hints): List<String> {
        val resp = send(htmlTexts, lang, cancel, hints)
        return parseResponse(resp) { json ->
            json.asJsonObject.getAsJsonArray("translations").map { it.asJsonObject.get("text").asString }
        }
    }

    private fun send(htmlTexts: List<String>, lang: String, cancel: CancelToken, hints: Hints): String {
        val body = JsonObject().apply {
            add("text", strings(htmlTexts)); addProperty("target_lang", targetCode(lang))
            addProperty("tag_handling", "html")
            // Not translated and not billed by DeepL.
            if (hints.context.isNotBlank()) addProperty("context", hints.context)
            hints.source?.let { addProperty("source_lang", it) }
        }
        val headers = mapOf("Authorization" to "DeepL-Auth-Key ${apiKey.trim()}")
        return http.postJson(endpoint(), headers, body.toString(), cancel)
    }

    companion object {
        fun targetCode(lang: String): String = when (val u = lang.trim().uppercase()) {
            "EN" -> "EN-US"
            "PT" -> "PT-BR"
            "ZH", "ZH-CN", "ZH-HANS" -> "ZH-HANS"
            "ZH-TW", "ZH-HANT" -> "ZH-HANT"
            else -> u
        }
    }
}

/** Azure AI Translator (formerly Microsoft Translator), API v3. */
class AzureTranslatorClient(
    private val endpoint: String, private val apiKey: String, private val region: String,
    private val http: HttpSupport = HttpSupport(),
) : MtClient {
    override val maxBatch = 100
    override fun translate(htmlTexts: List<String>, lang: String, cancel: CancelToken): List<String> {
        val to = URLEncoder.encode(targetCode(lang), Charsets.UTF_8)
        val url = "${endpoint.trim().trimEnd('/')}/translate?api-version=3.0&to=$to&textType=html"
        val headers = buildMap {
            put("Ocp-Apim-Subscription-Key", apiKey)
            if (region.isNotBlank()) put("Ocp-Apim-Subscription-Region", region.trim())
        }
        val body = JsonArray().apply { htmlTexts.forEach { add(JsonObject().apply { addProperty("Text", it) }) } }
        val resp = http.postJson(url, headers, body.toString(), cancel)
        return parseResponse(resp) { json ->
            json.asJsonArray.map { it.asJsonObject.getAsJsonArray("translations")[0].asJsonObject.get("text").asString }
        }
    }

    companion object {
        fun targetCode(lang: String) = when (lang.trim().lowercase()) {
            "zh", "zh-cn", "zh-hans" -> "zh-Hans"
            "zh-tw", "zh-hant" -> "zh-Hant"
            else -> lang.trim()
        }
    }
}

/** LibreTranslate (self-hosted or hosted). */
class LibreTranslateClient(
    private val baseUrl: String, private val apiKey: String, private val http: HttpSupport = HttpSupport(),
) : MtClient {
    override val maxBatch = 50
    override fun translate(htmlTexts: List<String>, lang: String, cancel: CancelToken): List<String> {
        val body = JsonObject().apply {
            add("q", strings(htmlTexts)); addProperty("source", "auto")
            addProperty("target", lang.trim().substringBefore('-').lowercase().let { if (lang.trim().lowercase() == "zh-tw") "zt" else it })
            addProperty("format", "html")
            if (apiKey.isNotBlank()) addProperty("api_key", apiKey)
        }
        val resp = http.postJson("${baseUrl.trim().trimEnd('/')}/translate", emptyMap(), body.toString(), cancel)
        return parseResponse(resp) { json ->
            val t = json.asJsonObject.get("translatedText")
            if (t.isJsonArray) t.asJsonArray.map { it.asString } else listOf(t.asString)
        }
    }
}
