package io.github.mgalbis.mdtranslator

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.components.JBPasswordField
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import java.awt.BorderLayout
import java.awt.CardLayout
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JSpinner
import javax.swing.SpinnerNumberModel
import javax.swing.SwingUtilities

class MdTranslatorConfigurable : Configurable {
    private val combo = ComboBox(Provider.entries.toTypedArray())
    private val cards = JPanel(CardLayout())
    private val fieldInputs = HashMap<Provider, Map<String, JBTextField>>()
    private val keyInputs = HashMap<Provider, JBPasswordField>()
    private val loadedKeys = HashMap<Provider, String>()
    private val lang = JBTextField()
    private val concurrency = JSpinner(SpinnerNumberModel(4, 1, 16, 1))
    private var panel: JPanel? = null

    override fun getDisplayName() = "MD Translator"

    override fun createComponent(): JComponent {
        for (p in Provider.entries) {
            val inputs = p.fields.associate { it.id to JBTextField() }
            fieldInputs[p] = inputs
            val key = JBPasswordField().also { keyInputs[p] = it }
            val form = FormBuilder.createFormBuilder().addComponent(com.intellij.ui.components.JBLabel(p.help))
            for (f in p.fields) {
                form.addLabeledComponent(f.label + ":", inputs.getValue(f.id))
                if (f.hint.isNotEmpty()) form.addTooltip(f.hint)
            }
            form.addLabeledComponent(if (p.keyRequired) "API key:" else "API key (optional):", key)
                .addTooltip("Stored in the IDE credential store, one per provider.")
            cards.add(JPanel(BorderLayout()).apply { add(form.panel, BorderLayout.NORTH) }, p.name)
        }
        combo.addActionListener { showCard() }

        panel = FormBuilder.createFormBuilder()
            .addLabeledComponent("Provider:", combo)
            .addComponent(cards)
            .addSeparator()
            .addLabeledComponent("Target language:", lang)
            .addTooltip("Language code, e.g. es, en, fr, pt-BR, zh-CN. Each provider maps common codes to its own format.")
            .addLabeledComponent("Parallel requests:", concurrency)
            .addTooltip("Chunks translated at the same time. Lower it if the API returns rate-limit (429) errors.")
            .addComponentFillVertically(JPanel(), 0)
            .panel
        reset()
        return panel!!
    }

    private fun showCard() = (cards.layout as CardLayout).show(cards, (combo.selectedItem as Provider).name)

    override fun isModified(): Boolean {
        val s = MdTranslatorSettings.get()
        if (combo.selectedItem != s.provider || lang.text != s.state.targetLanguage ||
            (concurrency.value as Int) != s.state.concurrency) return true
        return Provider.entries.any { p ->
            fieldInputs.getValue(p).any { (id, tf) -> tf.text.trim() != shown(s, p, id) } ||
                String(keyInputs.getValue(p).password) != loadedKeys[p].orEmpty()
        }
    }

    private fun shown(s: MdTranslatorSettings, p: Provider, id: String) =
        s.field(p, id).ifEmpty { p.fields.first { it.id == id }.default }

    override fun apply() {
        val s = MdTranslatorSettings.get()
        s.provider = combo.selectedItem as Provider
        s.state.targetLanguage = lang.text.trim().ifEmpty { "es" }
        s.state.concurrency = concurrency.value as Int
        val changedKeys = HashMap<Provider, String>()
        for (p in Provider.entries) {
            fieldInputs.getValue(p).forEach { (id, tf) -> s.setField(p, id, tf.text) }
            val key = String(keyInputs.getValue(p).password)
            if (key != loadedKeys[p].orEmpty()) { changedKeys[p] = key; loadedKeys[p] = key }
        }
        if (changedKeys.isNotEmpty()) ApplicationManager.getApplication().executeOnPooledThread {
            changedKeys.forEach { (p, k) -> s.setApiKey(p, k) }
        }
        s.cache.clear()
    }

    override fun reset() {
        val s = MdTranslatorSettings.get()
        combo.selectedItem = s.provider
        lang.text = s.state.targetLanguage
        concurrency.value = s.state.concurrency
        for (p in Provider.entries) fieldInputs.getValue(p).forEach { (id, tf) -> tf.text = shown(s, p, id) }
        showCard()
        ApplicationManager.getApplication().executeOnPooledThread {
            val keys = Provider.entries.associateWith { s.apiKey(it) }
            SwingUtilities.invokeLater {
                keys.forEach { (p, k) -> loadedKeys[p] = k; keyInputs[p]?.text = k }
            }
        }
    }

    override fun disposeUIResources() { panel = null }
}
