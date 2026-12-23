package io.github.mgalbis.mdtranslator

/** Markdown with the untranslatable parts swapped for `{{P<n>}}` tokens. */
class Preprocessed(val text: String, val placeholders: List<String>)

object MarkdownPreprocessor {
    private val FRONT_MATTER = Regex("""\A(---|\+\+\+)\n[\s\S]*?\n\1[ \t]*(?:\n|\z)""")
    private val MATH = Regex("""\$\$[\s\S]*?\$\$""")
    private val INLINE_CODE = Regex("""(?<!`)(`+)(?!`)[^\n]+?(?<!`)\1(?!`)""")
    private val LINK_DEST = Regex("""\]\(\s*<?([^)\s>]+)>?""")
    private val BARE_URL = Regex("""https?://[^\s<>()\]]+""")
    private val TOKEN = Regex("""\{\{\s*P(\d+)\s*}}""")

    fun token(i: Int) = "{{P$i}}"

    fun tokenIds(s: String): List<Int> = TOKEN.findAll(s).map { it.groupValues[1].toInt() }.toList()

    fun preprocess(markdown: String): Preprocessed {
        val holders = ArrayList<String>()
        fun hold(s: String): String { holders += s; return token(holders.size - 1) }

        var text = markdown.replace("\r\n", "\n")
        text = FRONT_MATTER.replace(text) { m ->
            val body = m.value.removeSuffix("\n")
            hold(body) + if (m.value.endsWith("\n")) "\n" else ""
        }
        text = holdFences(text, ::hold)
        text = MATH.replace(text) { hold(it.value) }
        text = INLINE_CODE.replace(text) { hold(it.value) }
        text = LINK_DEST.replace(text) { m ->
            val url = m.groupValues[1]
            if (TOKEN.matches(url)) m.value else m.value.replace(url, hold(url))
        }
        text = BARE_URL.replace(text) { hold(it.value) }
        return Preprocessed(text, holders)
    }

    fun restore(text: String, placeholders: List<String>): String {
        var out = text
        repeat(3) {
            if (!TOKEN.containsMatchIn(out)) return out
            out = TOKEN.replace(out) { m ->
                placeholders.getOrNull(m.groupValues[1].toInt()) ?: m.value
            }
        }
        return out
    }

    /** Replaces each whole fenced block (``` or ~~~, any length >= 3) by one token. */
    private fun holdFences(text: String, hold: (String) -> String): String {
        val lines = text.split("\n")
        val out = StringBuilder()
        var i = 0
        while (i < lines.size) {
            val open = Regex("""^ {0,3}(`{3,}|~{3,})""").find(lines[i])
            if (open == null) {
                out.append(lines[i]); if (i < lines.size - 1) out.append('\n'); i++; continue
            }
            val marker = open.groupValues[1]
            val ch = marker[0]
            var j = i + 1
            var closed = false
            while (j < lines.size) {
                val t = lines[j].trim()
                if (t.length >= marker.length && t.all { it == ch }) { closed = true; break }
                j++
            }
            val end = if (closed) j else lines.size - 1
            out.append(hold(lines.subList(i, end + 1).joinToString("\n")))
            if (end < lines.size - 1) out.append('\n')
            i = end + 1
        }
        return out.toString()
    }
}
