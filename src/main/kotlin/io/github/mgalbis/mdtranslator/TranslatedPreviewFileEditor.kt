package io.github.mgalbis.mdtranslator

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.jcef.JBCefApp
import com.intellij.ui.jcef.JBCefBrowser
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.beans.PropertyChangeListener
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.text.html.HTMLEditorKit

/** Right-hand pane: translated HTML rendering with Translate / Refresh buttons. */
class TranslatedPreviewFileEditor(private val file: VirtualFile) : UserDataHolderBase(), FileEditor {
    private val generation = AtomicInteger()
    @Volatile private var cancelToken: CancelToken? = null
    private val status = JBLabel(" ")
    private val translateBtn = JButton("Translate")
    private val refreshBtn = JButton("Refresh")
    private val browser: JBCefBrowser? = if (JBCefApp.isSupported()) JBCefBrowser() else null
    private val fallback: JEditorPane? = if (browser == null) JEditorPane().apply {
        isEditable = false; editorKit = HTMLEditorKit(); contentType = "text/html"
    } else null
    private var busy = false
    private val root = JPanel(BorderLayout())

    private val extensions = listOf(TablesExtension.create(), StrikethroughExtension.create())
    private val parser = Parser.builder().extensions(extensions).build()
    private val renderer = HtmlRenderer.builder().extensions(extensions).escapeHtml(true).sanitizeUrls(true).build()

    init {
        browser?.let { Disposer.register(this, it) }
        val bar = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(translateBtn); add(refreshBtn); add(status)
        }
        translateBtn.toolTipText = "Translate this file (reuses cached chunks)"
        refreshBtn.toolTipText = "Re-translate everything, ignoring the cache"
        translateBtn.addActionListener { if (busy) cancelRun() else run(useCache = true) }
        refreshBtn.addActionListener { run(useCache = false) }
        root.add(bar, BorderLayout.NORTH)
        root.add(browser?.component ?: JBScrollPane(fallback), BorderLayout.CENTER)
        show("<p><i>Press <b>Translate</b> to translate this file.</i></p>")
    }

    private fun run(useCache: Boolean) {
        val text = ReadAction.compute<String, RuntimeException> {
            FileDocumentManager.getInstance().getDocument(file)?.text
                ?: String(file.contentsToByteArray(), Charsets.UTF_8)
        }
        val settings = MdTranslatorSettings.get()
        val st = settings.state
        val lang = st.targetLanguage
        val baseCfg = settings.activeConfig()
        val concurrency = st.concurrency
        val gen = generation.incrementAndGet()
        cancelToken?.cancel()
        val token = CancelToken().also { cancelToken = it }
        setBusy(true, "Translating…")

        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                val cfg = baseCfg.copy(apiKey = settings.apiKey(baseCfg.provider))
                val translator = MarkdownTranslator(ProviderFactory.create(cfg), settings.cache, cfg.cacheScope())
                val result = translator.translate(text, lang, useCache, concurrency, token) { done, total ->
                    if (gen == generation.get()) SwingUtilities.invokeLater { status.text = "Translating… $done/$total" }
                }
                val html = renderer.render(parser.parse(result.markdown))
                SwingUtilities.invokeLater {
                    if (gen != generation.get()) return@invokeLater
                    show(html)
                    setBusy(false, if (result.untranslatedChunks > 0)
                        "Done; ${result.untranslatedChunks} chunk(s) left untranslated (incomplete or altered model response)" else "Done")
                }
            } catch (e: Throwable) {
                SwingUtilities.invokeLater {
                    if (gen != generation.get()) return@invokeLater
                    show("<p style='color:#c33'><b>Translation failed:</b> ${escape(e.message ?: e.toString())}</p>")
                    setBusy(false, "Failed")
                }
            }
        }
    }

    private fun setBusy(busy: Boolean, msg: String) {
        this.busy = busy
        translateBtn.text = if (busy) "Cancel" else "Translate"
        refreshBtn.isEnabled = !busy
        status.text = msg
    }

    private fun cancelRun() {
        generation.incrementAndGet()
        cancelToken?.cancel()
        setBusy(false, "Cancelled")
    }

    private fun show(body: String) {
        val dark = !JBColor.isBright()
        val fg = if (dark) "#bcbec4" else "#222"
        val bg = if (dark) "#1e1f22" else "#fff"
        val code = if (dark) "#2b2d30" else "#f3f3f3"
        val html = """<html><head><meta charset="utf-8"><style>
            body{font-family:sans-serif;color:$fg;background:$bg;padding:8px 16px;line-height:1.5}
            pre,code{background:$code;font-family:monospace}pre{padding:8px;overflow:auto}
            table{border-collapse:collapse}td,th{border:1px solid #888;padding:4px 8px}
            a{color:#589df6}blockquote{border-left:3px solid #888;margin-left:0;padding-left:12px}
            </style></head><body>$body</body></html>"""
        browser?.loadHTML(html) ?: run { fallback!!.text = html; fallback.caretPosition = 0 }
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    override fun getComponent(): JComponent = root
    override fun getPreferredFocusedComponent(): JComponent = translateBtn
    override fun getName() = "Translated Preview"
    override fun setState(state: FileEditorState) {}
    override fun isModified() = false
    override fun isValid() = file.isValid
    override fun addPropertyChangeListener(l: PropertyChangeListener) {}
    override fun removePropertyChangeListener(l: PropertyChangeListener) {}
    override fun getFile(): VirtualFile = file
    override fun dispose() { generation.incrementAndGet(); cancelToken?.cancel() }
}
