package io.github.mgalbis.mdtranslator

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MarkdownTranslatorTest {
    private fun llm(f: (String, String, CancelToken) -> String) = LlmChunkTranslator(ChatClient { s, u, c -> f(s, u, c) })

    private val doc = """
        ---
        title: Hello
        ---
        # Title

        Some text with `code` and a [link](https://example.com/a_b) plus https://foo.bar/x.

        ```kotlin
        # not a heading
        val x = 1
        ```

        $$
        a^2
        $$

        ## Second
        More text.
    """.trimIndent() + "\n"

    @Test fun preprocessRoundTrips() {
        val p = MarkdownPreprocessor.preprocess(doc)
        assertFalse(p.text.contains("val x"))
        assertFalse(p.text.contains("example.com"))
        assertFalse(p.text.contains("title: Hello"))
        assertEquals(doc, MarkdownPreprocessor.restore(p.text, p.placeholders))
    }

    @Test fun translatesOnlyProse() {
        val seen = mutableListOf<String>()
        val t = MarkdownTranslator(llm { _, u, _ -> seen += u; u.replace("Some text with", "Texto con").replace("More text.", "Mas texto.") },
            ChunkCache(), "s")
        val r = t.translate(doc, "es")
        assertEquals(0, r.untranslatedChunks)
        assertTrue(r.markdown.contains("Texto con"))
        assertTrue(r.markdown.contains("val x = 1"))
        assertTrue(r.markdown.contains("(https://example.com/a_b)"))
        assertTrue(seen.none { it.contains("val x") })
    }

    @Test fun fallsBackWhenPlaceholderDropped() {
        val t = MarkdownTranslator(llm { _, u, _ -> u.replace(Regex("""\{\{P\d+}}"""), "") }, ChunkCache(), "s")
        val r = t.translate(doc, "es")
        assertTrue(r.untranslatedChunks > 0)
        assertEquals(doc, r.markdown)
    }

    @Test fun cacheAvoidsSecondCall() {
        var calls = 0
        val t = MarkdownTranslator(llm { _, u, _ -> calls++; u }, ChunkCache(), "s")
        t.translate(doc, "es"); val first = calls
        t.translate(doc, "es")
        assertEquals(first, calls)
    }

    @Test fun openAiClientParsesResponse() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var auth: String? = null
        server.createContext("/v1/chat/completions") { ex ->
            auth = ex.requestHeaders.getFirst("Authorization")
            val resp = """{"choices":[{"message":{"content":"hola"}}]}""".toByteArray()
            ex.sendResponseHeaders(200, resp.size.toLong()); ex.responseBody.use { it.write(resp) }
        }
        server.start()
        try {
            val c = OpenAiChatClient(EndpointConfig("http://127.0.0.1:${server.address.port}/v1/", "k", "m"))
            assertEquals("hola", c.complete("s", "hello", CancelToken()))
            assertEquals("Bearer k", auth)
        } finally { server.stop(0) }
    }

    private val longDoc = (1..8).joinToString("\n") { "# H$it\n\ntext $it\n" }

    @Test fun runsInParallelAndKeepsOrder() {
        val inFlight = AtomicInteger(); val peak = AtomicInteger()
        val t = MarkdownTranslator(llm { _, u, _ ->
            peak.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
            Thread.sleep(100 - (u.lines().first().drop(3).toIntOrNull() ?: 0) * 5L)
            inFlight.decrementAndGet(); u.replace("text", "texto")
        }, ChunkCache(), "s")
        val r = t.translate(longDoc, "es", concurrency = 4)
        assertTrue(peak.get() in 2..4, "peak=${peak.get()}")
        assertEquals(longDoc.replace("text", "texto"), r.markdown)
    }

    @Test fun cancelStopsWork() {
        val token = CancelToken()
        val calls = AtomicInteger()
        val t = MarkdownTranslator(llm { _, u, c -> calls.incrementAndGet(); c.sleep(5000); u }, ChunkCache(), "s")
        Thread { Thread.sleep(200); token.cancel() }.start()
        val start = System.currentTimeMillis()
        assertFailsWith<CancellationException> { t.translate(longDoc, "es", concurrency = 2, cancel = token) }
        assertTrue(System.currentTimeMillis() - start < 3000)
    }

    @Test fun errorFailsFast() {
        val t = MarkdownTranslator(llm { _, _, _ -> throw RuntimeException("boom") }, ChunkCache(), "s")
        assertEquals("boom", assertFailsWith<RuntimeException> { t.translate(longDoc, "es") }.message)
    }

    @Test fun diskCachePersists() {
        val f = Files.createTempDirectory("mdt").resolve("cache.json")
        var calls = 0
        val client = ChatClient { _, u, _ -> calls++; u }
        MarkdownTranslator(LlmChunkTranslator(client), ChunkCache(file = f), "s").translate(doc, "es")
        val first = calls
        MarkdownTranslator(LlmChunkTranslator(client), ChunkCache(file = f), "s").translate(doc, "es")
        assertEquals(first, calls)
    }

    @Test fun retriesOn429() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val hits = AtomicInteger()
        server.createContext("/v1/chat/completions") { ex ->
            if (hits.incrementAndGet() == 1) {
                ex.responseHeaders.add("Retry-After", "0"); ex.sendResponseHeaders(429, -1)
            } else {
                val resp = """{"choices":[{"message":{"content":"ok"}}]}""".toByteArray()
                ex.sendResponseHeaders(200, resp.size.toLong()); ex.responseBody.use { it.write(resp) }
            }
            ex.close()
        }
        server.start()
        try {
            val c = OpenAiChatClient(EndpointConfig("http://127.0.0.1:${server.address.port}/v1", "", "m"))
            assertEquals("ok", c.complete("s", "u", CancelToken()))
            assertEquals(2, hits.get())
        } finally { server.stop(0) }
    }
}
