package io.github.mgalbis.mdtranslator

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

// Fake provider endpoints. Request/response shapes follow each vendor's public API reference.

class Reply(val status: Int, val body: String, val headers: Map<String, String> = emptyMap(), val delayMs: Long = 0)

class Recorded(val path: String, val headers: Map<String, String>, val body: String)

class FakeServer(private val handler: (Recorded, Int) -> Reply) : AutoCloseable {
    val requests = CopyOnWriteArrayList<Recorded>()
    private val pool = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val url get() = "http://127.0.0.1:${server.address.port}"

    init {
        server.executor = pool
        server.createContext("/") { ex ->
            val rec = Recorded(
                ex.requestURI.toString(),
                ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.first() },
                ex.requestBody.readBytes().decodeToString(),
            )
            requests += rec
            val r = handler(rec, requests.size)
            if (r.delayMs > 0) Thread.sleep(r.delayMs)
            r.headers.forEach { (k, v) -> ex.responseHeaders.add(k, v) }
            val bytes = r.body.toByteArray()
            ex.sendResponseHeaders(r.status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) ex.responseBody.write(bytes)
            ex.close()
        }
        server.start()
    }

    override fun close() {
        server.stop(0)
        pool.shutdownNow()
    }
}

/** "Translation" used by the mocks: upper-cases text but leaves placeholders and tags alone. */
fun shout(s: String): String =
    Regex("""\{\{P\d+}}|<[^>]+>|&[#a-z0-9]+;|[^{<&]+|.""").findAll(s).joinToString("") {
        val v = it.value
        if (v.startsWith("{{") || v.startsWith("<") || v.startsWith("&")) v else v.uppercase()
    }

private fun obj(vararg p: Pair<String, Any>) = JsonObject().apply {
    p.forEach { (k, v) ->
        when (v) {
            is String -> addProperty(k, v)
            is com.google.gson.JsonElement -> add(k, v)
            else -> error("unsupported")
        }
    }
}

private fun arr(items: List<com.google.gson.JsonElement>) = JsonArray().apply { items.forEach { add(it) } }

/** Well-behaved answer for [p], shaped like the real API. */
fun happyReply(p: Provider, rec: Recorded): Reply {
    val json = JsonParser.parseString(rec.body)
    val body: com.google.gson.JsonElement = when (p) {
        Provider.OPENAI -> {
            val user = json.asJsonObject.getAsJsonArray("messages")[1].asJsonObject["content"].asString
            obj("choices" to arr(listOf(obj("message" to obj("content" to shout(user)), "finish_reason" to "stop"))))
        }
        Provider.ANTHROPIC -> {
            val user = json.asJsonObject.getAsJsonArray("messages")[0].asJsonObject["content"].asString
            obj("content" to arr(listOf(obj("type" to "text", "text" to shout(user)))), "stop_reason" to "end_turn")
        }
        Provider.GEMINI -> {
            val user = json.asJsonObject.getAsJsonArray("contents")[0].asJsonObject
                .getAsJsonArray("parts")[0].asJsonObject["text"].asString
            val content = obj("parts" to arr(listOf(obj("text" to shout(user)))))
            obj("candidates" to arr(listOf(obj("content" to content, "finishReason" to "STOP"))))
        }
        Provider.GOOGLE -> obj("data" to obj("translations" to arr(
            json.asJsonObject.getAsJsonArray("q").map { obj("translatedText" to shout(it.asString)) })))
        Provider.DEEPL -> obj("translations" to arr(
            json.asJsonObject.getAsJsonArray("text").map { obj("text" to shout(it.asString), "detected_source_language" to "EN") }))
        Provider.AZURE -> arr(json.asJsonArray.map {
            obj("translations" to arr(listOf(obj("text" to shout(it.asJsonObject["Text"].asString), "to" to "es"))))
        })
        Provider.LIBRETRANSLATE -> obj("translatedText" to arr(
            json.asJsonObject.getAsJsonArray("q").map { com.google.gson.JsonPrimitive(shout(it.asString)) }))
    }
    return Reply(200, body.toString())
}

fun configFor(p: Provider, url: String, extra: Map<String, String> = emptyMap()) =
    ProviderConfig(p, mapOf("baseUrl" to url, "endpoint" to url) + extra, "test-key")
