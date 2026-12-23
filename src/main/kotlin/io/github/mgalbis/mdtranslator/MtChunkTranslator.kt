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
class MtChunkTranslator(private val client: MtClient, private val maxBatchChars: Int = 20_000) : ChunkTranslator {
    override fun translate(chunk: String, lang: String, cancel: CancelToken): String {
        val seg = MarkdownSegmenter.split(chunk)
        if (seg.texts.isEmpty()) return chunk
        val html = seg.texts.map(::toHtml)
        val out = ArrayList<String>(html.size)
        for (batch in batches(html)) {
            cancel.check()
            val r = client.translate(batch, lang, cancel)
            if (r.size != batch.size) throw RuntimeException("Provider returned ${r.size} translations for ${batch.size} segments")
            r.mapTo(out, ::fromHtml)
        }
        return seg.render(out)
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
