package io.github.mgalbis.mdtranslator

import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ProvidersTest {
    /** Tiny fake server: records the last request and answers with [reply]. */
    private class Fake(val reply: (String) -> String) {
        val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var path = ""; var body = ""; var headers = mapOf<String, String>()
        init {
            server.createContext("/") { ex ->
                path = ex.requestURI.toString(); body = ex.requestBody.readBytes().decodeToString()
                headers = ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.first() }
                val resp = reply(body).toByteArray()
                ex.sendResponseHeaders(200, resp.size.toLong()); ex.responseBody.use { it.write(resp) }
            }
            server.start()
        }
        val url get() = "http://127.0.0.1:${server.address.port}"
        fun stop() = server.stop(0)
    }

    private fun <T> withFake(reply: (String) -> String, block: (Fake) -> T): T {
        val f = Fake(reply); try { return block(f) } finally { f.stop() }
    }

    private val none = CancelToken()

    @Test fun anthropic() = withFake({ """{"content":[{"type":"text","text":"ho"},{"type":"text","text":"la"}]}""" }) { f ->
        val out = AnthropicChatClient(f.url, "k1", "claude-x").complete("sys", "hi", none)
        assertEquals("hola", out)
        assertEquals("/v1/messages", f.path)
        assertEquals("k1", f.headers["x-api-key"]); assertTrue(f.headers.containsKey("anthropic-version"))
        val b = JsonParser.parseString(f.body).asJsonObject
        assertEquals("sys", b["system"].asString); assertEquals("claude-x", b["model"].asString)
    }

    @Test fun gemini() = withFake({ """{"candidates":[{"content":{"parts":[{"text":"hola"}]}}]}""" }) { f ->
        assertEquals("hola", GeminiChatClient(f.url, "k2", "gem-1").complete("sys", "hi", none))
        assertEquals("/v1beta/models/gem-1:generateContent", f.path)
        assertEquals("k2", f.headers["x-goog-api-key"])
        assertTrue(f.body.contains("system_instruction"))
    }

    @Test fun googleTranslate() = withFake({ """{"data":{"translations":[{"translatedText":"a"},{"translatedText":"b"}]}}""" }) { f ->
        assertEquals(listOf("a", "b"), GoogleTranslateClient(f.url, "k3").translate(listOf("x", "y"), "es", none))
        assertEquals("/language/translate/v2", f.path); assertEquals("k3", f.headers["x-goog-api-key"])
        val b = JsonParser.parseString(f.body).asJsonObject
        assertEquals("es", b["target"].asString); assertEquals("html", b["format"].asString)
    }

    @Test fun deepl() = withFake({ """{"translations":[{"detected_source_language":"EN","text":"hola"}]}""" }) { f ->
        val c = DeepLClient("key:fx")
        assertEquals("https://api-free.deepl.com/v2/translate", c.endpoint())
        assertEquals("https://api.deepl.com/v2/translate", DeepLClient("key").endpoint())
        assertEquals("EN-US", DeepLClient.targetCode("en")); assertEquals("ES", DeepLClient.targetCode("es"))
        val out = DeepLClient("k", baseUrl = f.url).translate(listOf("hello"), "es", none)
        assertEquals(listOf("hola"), out)
        assertEquals("/v2/translate", f.path); assertEquals("DeepL-Auth-Key k", f.headers["authorization"])
        val b = JsonParser.parseString(f.body).asJsonObject
        assertEquals("ES", b["target_lang"].asString); assertEquals("html", b["tag_handling"].asString)
    }

    @Test fun azure() = withFake({ """[{"translations":[{"text":"uno","to":"es"}]},{"translations":[{"text":"dos","to":"es"}]}]""" }) { f ->
        val out = AzureTranslatorClient(f.url, "k4", "westeurope").translate(listOf("one", "two"), "es", none)
        assertEquals(listOf("uno", "dos"), out)
        assertTrue(f.path.startsWith("/translate?api-version=3.0&to=es&textType=html"))
        assertEquals("k4", f.headers["ocp-apim-subscription-key"]); assertEquals("westeurope", f.headers["ocp-apim-subscription-region"])
        assertEquals("one", JsonParser.parseString(f.body).asJsonArray[0].asJsonObject["Text"].asString)
    }

    @Test fun libreTranslate() = withFake({ """{"translatedText":["a","b"]}""" }) { f ->
        assertEquals(listOf("a", "b"), LibreTranslateClient(f.url, "k5").translate(listOf("x", "y"), "pt-BR", none))
        assertEquals("/translate", f.path)
        val b = JsonParser.parseString(f.body).asJsonObject
        assertEquals("pt", b["target"].asString); assertEquals("k5", b["api_key"].asString)
    }

    @Test fun missingKeyIsReported() {
        val e = assertFailsWith<IllegalArgumentException> {
            ProviderFactory.create(ProviderConfig(Provider.DEEPL, emptyMap(), ""))
        }
        assertTrue(e.message!!.contains("API key"))
    }

    @Test fun cacheScopeIgnoresKey() {
        val a = ProviderConfig(Provider.OPENAI, mapOf("model" to "m"), "k1").cacheScope()
        assertEquals(a, ProviderConfig(Provider.OPENAI, mapOf("model" to "m"), "k2").cacheScope())
        assertTrue(a != ProviderConfig(Provider.OPENAI, mapOf("model" to "n"), "k1").cacheScope())
    }

    // --- Markdown handling for classic MT engines ---

    @Test fun segmenterKeepsStructure() {
        val chunk = "## Hello world\n\n- item one\n1. second {{P0}} thing\n> quote here\n\n| Name | Value |\n|---|:--:|\n| cat | {{P1}} |\n"
        val seg = MarkdownSegmenter.split(chunk)
        assertEquals(listOf("Hello world", "item one", "second {{P0}} thing", "quote here", "Name", "Value", "cat"), seg.texts)
        assertEquals(chunk, seg.render(seg.texts))
    }

    @Test fun mtAdapterTranslatesSegmentsAndProtectsPlaceholders() {
        val seen = mutableListOf<String>()
        val mt = object : MtClient {
            override val maxBatch = 2
            override fun translate(htmlTexts: List<String>, lang: String, cancel: CancelToken): List<String> {
                seen += htmlTexts
                return htmlTexts.map { it.replace("Hello", "Hola").replace("world", "mundo") }
            }
        }
        val out = MtChunkTranslator(mt).translate("# Hello {{P0}} world\n\ntext & <b>\n\n- Hello\n", "es", none)
        assertEquals("# Hola {{P0}} mundo\n\ntext & <b>\n\n- Hola\n", out)
        assertTrue(seen.any { it.contains("""<span translate="no" class="notranslate">{{P0}}</span>""") })
        assertTrue(seen.any { it.contains("text &amp; &lt;b&gt;") })
    }

    @Test fun fromHtmlDecodesAndStripsTags() {
        assertEquals("a & b <c> \"d\" {{P2}} é", MtChunkTranslator.fromHtml("a &amp; b &lt;c&gt; &quot;d&quot; <span class=\"notranslate\">{{P2}}</span> &#233;"))
    }
}
