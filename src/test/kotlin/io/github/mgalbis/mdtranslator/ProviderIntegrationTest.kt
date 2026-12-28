package io.github.mgalbis.mdtranslator

import com.google.gson.JsonParser
import java.nio.file.Files
import java.util.concurrent.CancellationException
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail

class ProviderIntegrationTest {
    private val doc = """
        # Title

        Some text with `code` and a [link](https://example.com/a) here.

        - [ ] first item
        - second **bold** item

        > quoted text

        | name | value |
        |------|-------|
        | cat  | `x`   |

        ```sh
        echo keep me
        ```
    """.trimIndent() + "\n"

    private fun run(cfg: ProviderConfig, text: String = doc, cancel: CancelToken = CancelToken()) =
        MarkdownTranslator(ProviderFactory.create(cfg), ChunkCache(), cfg.cacheScope())
            .translate(text, "es", cancel = cancel)

    /** Runs [check] for every provider and reports all failures at once. */
    private fun each(check: (Provider) -> Unit) {
        val bad = Provider.entries.mapNotNull { p -> runCatching { check(p) }.exceptionOrNull()?.let { "$p: ${it.message}" } }
        if (bad.isNotEmpty()) fail(bad.joinToString("\n", prefix = "\n"))
    }

    @Test fun endToEnd() = each { p ->
        FakeServer { r, _ -> happyReply(p, r) }.use { s ->
            val r = run(configFor(p, s.url))
            assertEquals(0, r.untranslatedChunks)
            for (keep in listOf("`code`", "(https://example.com/a)", "echo keep me", "| `x`", "- [ ] ", "|------|-------|")) {
                assertTrue(keep in r.markdown, "lost $keep in:\n${r.markdown}")
            }
            for (tr in listOf("# TITLE", "FIRST ITEM", "QUOTED TEXT", "NAME")) assertTrue(tr in r.markdown, "not translated: $tr")
        }
    }

    private fun failsWith(status: Int, expectedCalls: Int) = each { p ->
        FakeServer { _, _ -> Reply(status, """{"error":"nope-$status"}""", mapOf("Retry-After" to "0")) }.use { s ->
            val e = assertFailsWith<RuntimeException> { run(configFor(p, s.url), "hello\n") }
            assertTrue("$status" in e.message!! && "nope" in e.message!!, e.message)
            assertTrue("test-key" !in e.message!!, "key leaked")
            assertEquals(expectedCalls, s.requests.size, "calls for $status")
        }
    }

    @Test fun http400NotRetried() = failsWith(400, 1)
    @Test fun http401NotRetried() = failsWith(401, 1)
    @Test fun http429GivesUpAfterRetries() = failsWith(429, 4)

    private fun recoversFrom(status: Int) = each { p ->
        FakeServer { r, n -> if (n == 1) Reply(status, "busy", mapOf("Retry-After" to "0")) else happyReply(p, r) }.use { s ->
            assertEquals("HELLO\n", run(configFor(p, s.url), "hello\n").markdown)
        }
    }

    @Test fun http500GivesUpAfterRetries() = failsWith(500, 4)

    @Test fun xShouldRetryFalseIsHonoured() = each { p ->
        FakeServer { _, _ -> Reply(500, "no", mapOf("x-should-retry" to "false")) }.use { s ->
            assertFailsWith<RuntimeException> { run(configFor(p, s.url), "hello\n") }
            assertEquals(1, s.requests.size)
        }
    }

    @Test fun recoversFrom503() = recoversFrom(503)
    @Test fun recoversFrom500() = recoversFrom(500)
    @Test fun recoversFrom529Overloaded() = recoversFrom(529)

    private fun badBody(body: String) = each { p ->
        FakeServer { _, _ -> Reply(200, body) }.use { s ->
            val e = assertFailsWith<RuntimeException> { run(configFor(p, s.url), "hello\n") }
            assertTrue(e.message.orEmpty().contains(body.take(10)), "unhelpful error: ${e::class.simpleName}: ${e.message}")
        }
    }

    @Test fun htmlPageWith200GivesReadableError() = badBody("<html>captive portal login</html>")
    @Test fun unexpectedJsonGivesReadableError() = badBody("""{"message":"quota exceeded"}""")

    @Test fun cancelAbortsInFlightRequest() = each { p ->
        FakeServer { r, _ -> happyReply(p, r).let { Reply(200, it.body, delayMs = 5000) } }.use { s ->
            val token = CancelToken()
            Thread { Thread.sleep(300); token.cancel() }.start()
            val t0 = System.currentTimeMillis()
            assertFailsWith<CancellationException> { run(configFor(p, s.url), "hello\n", token) }
            assertTrue(System.currentTimeMillis() - t0 < 2000)
        }
    }

    private fun truncated(p: Provider, body: String) {
        FakeServer { _, _ -> Reply(200, body) }.use { s ->
            val input = "first sentence. second sentence.\n"
            val cfg = configFor(p, s.url)
            val translator = MarkdownTranslator(ProviderFactory.create(cfg), ChunkCache(), cfg.cacheScope())
            repeat(2) {
                val r = translator.translate(input, "es")
                assertEquals(input, r.markdown, "truncated output accepted")
                assertEquals(1, r.untranslatedChunks)
            }
            assertEquals(2, s.requests.size, "one call per run: no in-run retry, nothing cached")
        }
    }

    @Test fun openAiTruncationDetected() = truncated(Provider.OPENAI,
        """{"choices":[{"message":{"content":"PRIMERA"},"finish_reason":"length"}]}""")
    @Test fun anthropicTruncationDetected() = truncated(Provider.ANTHROPIC,
        """{"content":[{"type":"text","text":"PRIMERA"}],"stop_reason":"max_tokens"}""")
    @Test fun geminiTruncationDetected() = truncated(Provider.GEMINI,
        """{"candidates":[{"content":{"parts":[{"text":"PRIMERA"}]},"finishReason":"MAX_TOKENS"}]}""")

    @Test fun mtBatchesRespectProviderLimit() {
        val text = (1..230).joinToString("") { "- item $it\n" }
        for ((p, max) in listOf(Provider.GOOGLE to 100, Provider.AZURE to 100, Provider.LIBRETRANSLATE to 50, Provider.DEEPL to 50)) {
            FakeServer { r, _ -> happyReply(p, r) }.use { s ->
                val r = run(configFor(p, s.url), text)
                assertEquals(text.replace("item", "ITEM"), r.markdown)
                val detection = if (p == Provider.DEEPL) 1 else 0
                assertEquals((230 + max - 1) / max + detection, s.requests.size, "$p")
            }
        }
    }

    @Test fun deeplSendsTheSectionAsContext() {
        FakeServer { r, _ -> happyReply(Provider.DEEPL, r) }.use { s ->
            run(configFor(Provider.DEEPL, s.url), "## Providers\n\n| Kind | `id` |\n|---|---|\n| LLM | x |\n")
            val body = JsonParser.parseString(s.requests.last().body).asJsonObject
            val context = body["context"].asString
            assertTrue("## Providers" in context && "| Kind |" in context, context)
            assertTrue("{{P" !in context, context)
        }
    }

    @Test fun deeplReusesTheSampleTranslationAndStatesTheLanguage() {
        val file = Files.createTempDirectory("mdt").resolve("cache.json")
        val sentence = "This is clearly the longest sentence of the whole document."
        val text = "## Kind\n\n$sentence\n"
        FakeServer { r, _ -> happyReply(Provider.DEEPL, r) }.use { s ->
            val cfg = configFor(Provider.DEEPL, s.url)
            fun translate(md: String, useCache: Boolean = true) =
                MarkdownTranslator(ProviderFactory.create(cfg), ChunkCache(file = file), cfg.cacheScope())
                    .translate(md, "es", useCache).markdown
            fun body(i: Int) = JsonParser.parseString(s.requests[i].body).asJsonObject
            fun sent(i: Int) = body(i).getAsJsonArray("text").map { it.asString }

            val expected = "## KIND\n\n${sentence.uppercase()}\n"
            assertEquals(expected, translate(text))
            assertEquals(2, s.requests.size)
            assertEquals(listOf(sentence), sent(0))
            assertTrue(!body(0).has("source_lang"))
            assertEquals(listOf("Kind"), sent(1), "the sample is not sent again")
            assertEquals("EN", body(1)["source_lang"].asString)

            assertEquals(expected, translate(text))
            assertEquals(2, s.requests.size, "everything comes from the cache")

            translate("$text\n- More\n")
            assertEquals(listOf("Kind", "More"), sent(2), "after an edit the sample sentence is still not resent")
            assertEquals(3, s.requests.size)

            assertEquals(expected, translate(text, useCache = false))
            assertEquals(5, s.requests.size, "a refresh translates everything again, each text once")
            assertEquals(listOf("Kind"), sent(4))
        }
    }

    @Test fun mtCountMismatchFails() {
        FakeServer { _, _ -> Reply(200, """{"translatedText":["only one"]}""") }.use { s ->
            assertFailsWith<RuntimeException> { run(configFor(Provider.LIBRETRANSLATE, s.url), "- a\n- b\n") }
        }
    }

    @Ignore("Known bug: zh-Hant is sent as zh (Simplified) instead of zt")
    @Test fun libreTraditionalChineseCodes() {
        for (code in listOf("zh-TW", "zh-Hant")) {
            FakeServer { r, _ -> happyReply(Provider.LIBRETRANSLATE, r) }.use { s ->
                LibreTranslateClient(s.url, "").translate(listOf("a"), code, CancelToken())
                assertTrue(""""target":"zt"""" in s.requests[0].body, "$code -> ${s.requests[0].body}")
            }
        }
    }
}
