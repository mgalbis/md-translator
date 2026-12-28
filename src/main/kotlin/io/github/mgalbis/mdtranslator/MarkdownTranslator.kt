package io.github.mgalbis.mdtranslator

import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** An LLM chat endpoint: system prompt + user message in, text out. */
fun interface ChatClient {
    fun complete(system: String, user: String, cancel: CancelToken): String
}

/** Translates one Markdown chunk (placeholders `{{Pn}}` must come back untouched). */
fun interface ChunkTranslator {
    fun translate(chunk: String, lang: String, cancel: CancelToken): String

    /** Called once per document, before its chunks. */
    fun prepare(text: String, lang: String, memory: Memory, cancel: CancelToken): Prepared = Prepared(this, null)
}

/** The translator to use for a document and, if it was determined, the document's [source] language. */
class Prepared(val translator: ChunkTranslator, val source: String?)

/** What a translator may remember between runs. Nothing is read back when refreshing. */
class Memory(private val cache: ChunkCache, private val scope: String, private val useCache: Boolean) {
    fun get(kind: String, text: String): String? = if (useCache) cache.get(cache.key(scope, kind, text)) else null
    fun put(kind: String, text: String, value: String) = cache.put(cache.key(scope, kind, text), value)
}

/** Chunk translator backed by an LLM. */
class LlmChunkTranslator(private val client: ChatClient) : ChunkTranslator {
    override fun translate(chunk: String, lang: String, cancel: CancelToken) =
        client.complete(systemPrompt(lang), chunk, cancel)

    companion object {
        fun systemPrompt(lang: String) = """
            You are a professional translator of Markdown documents.
            Translate the user's message into the language with BCP-47 code "$lang".
            Rules:
            - Preserve all Markdown syntax (headings, lists, tables, emphasis, link structure, blockquotes) exactly.
            - Tokens that look like {{P0}}, {{P1}}... are placeholders for content that must not change. Copy each one verbatim, exactly once, in a sensible position. Never translate, rename, reorder-into-text or drop them.
            - Do not add explanations, notes or code fences around the result. Output only the translated Markdown.
        """.trimIndent()
    }
}

class TranslationResult(val markdown: String, val untranslatedChunks: Int)

/** What every chunk of one translation run shares. */
private class Run(
    val translator: ChunkTranslator, val scope: String, val lang: String, val useCache: Boolean, val cancel: CancelToken,
)

class MarkdownTranslator(
    private val client: ChunkTranslator,
    private val cache: ChunkCache,
    private val cacheScope: String,
    private val maxChunkChars: Int = 4000,
) {
    /**
     * Translates chunks concurrently (at most [concurrency] requests in flight) and
     * reassembles them in order. [onProgress] may be called from worker threads.
     * Any request failure cancels the rest and is rethrown.
     */
    fun translate(
        markdown: String,
        lang: String,
        useCache: Boolean = true,
        concurrency: Int = 4,
        cancel: CancelToken = CancelToken(),
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): TranslationResult {
        val pre = MarkdownPreprocessor.preprocess(markdown)
        val chunks = chunk(pre.text, maxChunkChars)
        val done = AtomicInteger()
        val threads = concurrency.coerceIn(1, 16).coerceAtMost(maxOf(1, chunks.size))
        val pool = Executors.newFixedThreadPool(threads) { r -> Thread(r, "md-translator").apply { isDaemon = true } }
        onProgress(0, chunks.size)
        try {
            val prepared = client.prepare(pre.text, lang, Memory(cache, cacheScope, useCache), cancel)
            val source = prepared.source
            // Part of the key, so that translations made without knowing the language are not reused.
            val scope = if (source == null) cacheScope else "$cacheScope\u0000source=$source"
            val run = Run(prepared.translator, scope, lang, useCache, cancel)
            val futures = chunks.map { c ->
                pool.submit(Callable<Pair<String, Boolean>> {
                    cancel.check()
                    val translated = if (isTrivial(c)) c else translateChunk(c, run)
                    val out = (translated ?: c) to (translated != null)
                    onProgress(done.incrementAndGet(), chunks.size)
                    out
                })
            }
            val sb = StringBuilder()
            var failed = 0
            for (f in futures) {
                try {
                    val (text, ok) = f.get()
                    sb.append(text); if (!ok) failed++
                } catch (e: ExecutionException) {
                    cancel.cancel()
                    throw e.cause ?: e
                } catch (e: InterruptedException) {
                    cancel.cancel()
                    throw CancellationException("Translation cancelled")
                }
            }
            return TranslationResult(MarkdownPreprocessor.restore(sb.toString(), pre.placeholders), failed)
        } finally {
            pool.shutdownNow()
            cache.flush()
        }
    }

    private fun isTrivial(c: String) = c.isBlank() || c.trim().matches(Regex("""(\{\{P\d+}}\s*)+"""))

    private fun translateChunk(chunk: String, run: Run): String? {
        val key = cache.key(run.scope, run.lang, chunk)
        if (run.useCache) cache.get(key)?.let { return it }
        val expected = MarkdownPreprocessor.tokenIds(chunk).sorted()
        repeat(2) {
            val raw = try {
                run.translator.translate(chunk, run.lang, run.cancel)
            } catch (e: IncompleteResponseException) {
                logger.warn("Chunk left untranslated: ${e.message}")
                return null // asking again for the same chunk would most likely stop at the same place
            }
            val out = stripWrappingFence(raw).trim('\n').let {
                chunk.takeWhile { c -> c == '\n' } + it + chunk.takeLastWhile { c -> c == '\n' }
            }
            if (MarkdownPreprocessor.tokenIds(out).sorted() == expected) {
                cache.put(key, out); return out
            }
        }
        return null
    }

    private fun stripWrappingFence(s: String): String {
        val t = s.trim()
        if (t.startsWith("```") && t.endsWith("```") && t.length > 6) {
            return t.substringAfter('\n').removeSuffix("```").trimEnd()
        }
        return s
    }

    companion object {
        private val logger = System.getLogger(MarkdownTranslator::class.java.name)
        private fun System.Logger.warn(msg: String) = log(System.Logger.Level.WARNING, msg)

        /**
         * Splits at headings, and at blank lines once a chunk grows past [max] chars.
         * Text with no such boundary is split between lines at twice [max].
         */
        fun chunk(text: String, max: Int = 4000): List<String> {
            val lines = text.split(Regex("(?<=\n)")).filter { it.isNotEmpty() }
            val chunks = ArrayList<String>()
            val cur = StringBuilder()
            for (l in lines) {
                val heading = Regex("""^#{1,6}\s""").containsMatchIn(l)
                val tooLong = cur.length + l.length > max * 2
                val paragraphEnd = cur.length >= max && l.isBlank()
                val boundary = heading || tooLong || paragraphEnd
                if (cur.isNotEmpty() && boundary) {
                    chunks += cur.toString(); cur.setLength(0)
                }
                cur.append(l)
            }
            if (cur.isNotEmpty()) chunks += cur.toString()
            return chunks
        }
    }
}
