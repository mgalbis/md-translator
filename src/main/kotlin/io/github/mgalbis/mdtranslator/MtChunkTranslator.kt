package io.github.mgalbis.mdtranslator

sealed interface Part {
    data class Lit(val s: String) : Part
    data class Seg(val idx: Int, val lead: String, val trail: String) : Part
}

/** A chunk cut into literal Markdown syntax and translatable text segments. */
class Segmented(val parts: List<Part>, val texts: List<String>) {
    fun render(translated: List<String>): String {
        val sb = StringBuilder()
        for (p in parts) when (p) {
            is Part.Lit -> sb.append(p.s)
            is Part.Seg -> sb.append(p.lead).append(translated[p.idx].trim()).append(p.trail)
        }
        return sb.toString()
    }
}

/**
 * Splits Markdown into plain-text segments, keeping heading/list/quote markers and table
 * pipes out of them, so classic MT engines never see (or mangle) the structure.
 */
object MarkdownSegmenter {
    private val PLACEHOLDER = Regex("""\{\{P\d+}}""")
    private val PREFIX = Regex("""^\s*(?:>\s*)*(?:(?:#{1,6}|[-*+]|\d+[.)])\s+(?:\[[ xX]]\s+)?)?""")
    private val TABLE_SEPARATOR = Regex("""^[\s|:\-]+$""")

    fun translatable(s: String) = PLACEHOLDER.replace(s, "").any { it.isLetter() }

    fun split(chunk: String): Segmented {
        val parts = ArrayList<Part>()
        val texts = ArrayList<String>()

        fun add(text: String) {
            val core = text.trim()
            if (!translatable(core)) { parts += Part.Lit(text); return }
            parts += Part.Seg(texts.size, text.takeWhile { it.isWhitespace() }, text.takeLastWhile { it.isWhitespace() })
            texts += core
        }

        chunk.split("\n").forEachIndexed { i, line ->
            if (i > 0) parts += Part.Lit("\n")
            when {
                line.isBlank() -> parts += Part.Lit(line)
                line.trimStart().startsWith("|") ->
                    if (TABLE_SEPARATOR.matches(line)) parts += Part.Lit(line)
                    else line.split("|").forEachIndexed { j, cell -> if (j > 0) parts += Part.Lit("|"); add(cell) }
                else -> {
                    val prefix = PREFIX.find(line)!!.value
                    parts += Part.Lit(prefix)
                    add(line.substring(prefix.length))
                }
            }
        }
        return Segmented(parts, texts)
    }
}

/** Adapts a [MtClient] to Markdown: segments, protects placeholders with notranslate spans, batches. */
class MtChunkTranslator(
    private val client: MtClient,
    private val maxBatchChars: Int = 20_000,
    private val source: String? = null,
    /** Translation already obtained for an HTML segment, if any. */
    private val known: (String) -> String? = { null },
) : ChunkTranslator {
    /**
     * Finds the document language by translating its longest sentences first. Those translations are kept,
     * so the same text is never sent (and billed) twice.
     */
    override fun prepare(text: String, lang: String, memory: Memory, cancel: CancelToken): Prepared {
        val sample = if (client.detectsSource) sample(text) else emptyList()
        if (sample.isEmpty()) return Prepared(this, null)
        val id = sample.joinToString("\n")
        val fresh = HashMap<String, String>()
        var detected = memory.get("source-language", id)
        if (detected == null) {
            val context = PLACEHOLDER.replace(text, "").take(MAX_CONTEXT_CHARS)
            val result = client.translateDetecting(sample, lang, cancel, context)
            checkCount(result.translations, sample)
            sample.zip(result.translations).forEach { (html, translation) ->
                fresh[html] = translation
                memory.put("segment:$lang", html, translation)
            }
            detected = result.source?.also { memory.put("source-language", id, it) }
        }
        val lookup = { html: String -> fresh[html] ?: memory.get("segment:$lang", html) }
        return Prepared(MtChunkTranslator(client, maxBatchChars, detected, lookup), detected)
    }

    /**
     * Longest sentences, up to about [SAMPLE_CHARS]. Short fragments are left out because they are the ones
     * that need the language to be known; a document with nothing else is sampled as one joined text.
     */
    private fun sample(text: String): List<String> {
        val texts = MarkdownSegmenter.split(text).texts
        var chars = 0
        val sentences = texts.distinct()
            .filter { PLACEHOLDER.replace(it, "").length >= MIN_SENTENCE_CHARS }
            .sortedByDescending { it.length }
            .takeWhile { s -> (chars < SAMPLE_CHARS).also { chars += s.length } }
            .take(client.maxBatch)
        if (sentences.isNotEmpty()) return sentences.map(::toHtml)
        val joined = texts.joinToString("\n") { PLACEHOLDER.replace(it, "").trim() }.take(SAMPLE_CHARS)
        return if (joined.isBlank()) emptyList() else listOf(toHtml(joined))
    }

    private fun checkCount(translations: List<String>, sent: List<String>) {
        check(translations.size == sent.size) {
            "Provider returned ${translations.size} translations for ${sent.size} segments"
        }
    }

    override fun translate(chunk: String, lang: String, cancel: CancelToken): String {
        val seg = MarkdownSegmenter.split(chunk)
        if (seg.texts.isEmpty()) return chunk
        val html = seg.texts.map(::toHtml)
        val done = HashMap<String, String>()
        html.forEach { h -> known(h)?.let { done[h] = it } }
        // The whole section, so that a lone table cell or list item is not translated blind.
        val context = PLACEHOLDER.replace(chunk, "").take(MAX_CONTEXT_CHARS)
        for (batch in batches(html.filterNot(done::containsKey))) {
            cancel.check()
            val r = client.translate(batch, lang, cancel, Hints(context, source))
            checkCount(r, batch)
            batch.zip(r).forEach { (sent, got) -> done[sent] = got }
        }
        return seg.render(html.map { fromHtml(done.getValue(it)) })
    }

    private fun batches(items: List<String>): List<List<String>> {
        val res = ArrayList<List<String>>()
        var cur = ArrayList<String>(); var chars = 0
        for (s in items) {
            if (cur.isNotEmpty() && (cur.size >= client.maxBatch || chars + s.length > maxBatchChars)) {
                res += cur; cur = ArrayList(); chars = 0
            }
            cur += s; chars += s.length
        }
        if (cur.isNotEmpty()) res += cur
        return res
    }

    companion object {
        private const val MAX_CONTEXT_CHARS = 10_000
        private const val SAMPLE_CHARS = 500
        private const val MIN_SENTENCE_CHARS = 40
        private val PLACEHOLDER = Regex("""\{\{P\d+}}""")
        private val SPAN = Regex("""<span[^>]*>\s*(\{\{\s*P\d+\s*}})\s*</span>""")
        private val TAG = Regex("""</?[a-zA-Z][^>]*>""")
        private val ENTITY = Regex("""&(#x[0-9a-fA-F]+|#\d+|lt|gt|quot|apos|amp);""")

        fun toHtml(text: String): String {
            val esc = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            return PLACEHOLDER.replace(esc) { """<span translate="no" class="notranslate">${it.value}</span>""" }
        }

        fun fromHtml(html: String): String {
            val noTags = TAG.replace(SPAN.replace(html) { it.groupValues[1] }, "")
            return ENTITY.replace(noTags) {
                when (val e = it.groupValues[1]) {
                    "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "amp" -> "&"
                    else -> runCatching {
                        (if (e[1] == 'x') e.substring(2).toInt(16) else e.substring(1).toInt()).let { cp -> String(Character.toChars(cp)) }
                    }.getOrDefault(it.value)
                }
            }
        }
    }
}
