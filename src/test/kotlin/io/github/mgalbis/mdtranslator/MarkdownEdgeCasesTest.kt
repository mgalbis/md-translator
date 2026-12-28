package io.github.mgalbis.mdtranslator

import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MarkdownEdgeCasesTest {
    private fun llm(md: String) = MarkdownTranslator(ChunkTranslator { c, _, _ -> shout(c) }, ChunkCache(), "s")
        .translate(md, "es").markdown

    private val segments = mutableListOf<String>()
    private fun mt(md: String): String {
        val client = object : MtClient {
            override val maxBatch = 50
            override fun translate(htmlTexts: List<String>, lang: String, cancel: CancelToken): List<String> {
                segments += htmlTexts
                return htmlTexts.map(::shout)
            }
        }
        return MarkdownTranslator(MtChunkTranslator(client), ChunkCache(), "s").translate(md, "es").markdown
    }

    private fun kept(out: String, s: String) = assertTrue(s in out, "expected <$s> in:\n$out")

    @Ignore("Known bug: indented code blocks are not protected")
    @Test fun indentedCodeBlockUntouched() = kept(llm("text\n\n    val x = 1\n\nmore\n"), "    val x = 1")
    @Ignore("Known bug: fences inside blockquotes are not protected")
    @Test fun fenceInsideBlockquoteUntouched() = kept(llm("> ```\n> val x = 1\n> ```\n"), "val x = 1")
    @Ignore("Known bug: HTML is sent to MT engines as text")
    @Test fun htmlBlockAttributesUntouched() = kept(mt("<div class=\"note\">\n"), "class=\"note\"")
    @Ignore("Known bug: reference definition labels are sent for translation")
    @Test fun referenceLinkDefinitionSurvives() = kept(mt("see [docs][ref]\n\n[ref]: https://example.com\n"), "[ref]: https://example.com")
    @Ignore("Known bug: reference labels are sent for translation")
    @Test fun referenceLinkUsageSurvives() = kept(mt("see [docs][ref]\n\n[ref]: https://example.com\n"), "[DOCS][ref]")
    @Test fun githubAlertMarkerSurvives() = kept(mt("> [!NOTE]\n> careful\n"), "[!NOTE]")
    @Ignore("Known bug: an escaped pipe splits the table cell")
    @Test fun escapedPipeInTableCell() {
        mt("| a \\| b | c |\n|---|---|\n")
        assertEquals(listOf("a \\| b", "c"), segments)
    }
    @Ignore("Known bug: MT engines receive hard-wrapped paragraphs line by line")
    @Test fun hardWrappedParagraphSentAsOneSegment() {
        mt("This sentence is wrapped\nacross two lines.\n")
        assertEquals(1, segments.size, "$segments")
    }
    @Ignore("Known bug: a literal {{P0}} in the source is replaced")
    @Test fun literalPlaceholderInSourceSurvives() = kept(llm("use {{P0}} and `x`\n"), "{{P0}}")
    @Test fun longSectionWithoutBlankLinesIsSplit() {
        val text = (1..1000).joinToString("") { "- item number $it in a list\n" }
        val max = MarkdownTranslator.chunk(text).maxOf { it.length }
        assertTrue(max <= 8000, "largest chunk is $max chars")
    }
}
