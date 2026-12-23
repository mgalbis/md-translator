package io.github.mgalbis.mdtranslator

import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.Credentials
import com.intellij.credentialStore.generateServiceName
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import java.nio.file.Path

@Service(Service.Level.APP)
@State(name = "MdTranslatorSettings", storages = [Storage("md-translator.xml")])
class MdTranslatorSettings : PersistentStateComponent<MdTranslatorSettings.State> {
    class State {
        var provider: String = Provider.OPENAI.name
        var targetLanguage: String = "es"
        var concurrency: Int = 4

        /** Per-provider fields, keyed "<PROVIDER>.<fieldId>"; a blank/missing value means "use the default". */
        var fields: MutableMap<String, String> = HashMap()

        // Legacy (single OpenAI-compatible endpoint); only read as a fallback for OPENAI.
        var baseUrl: String = ""
        var model: String = ""
    }

    private var state = State()
    val cache = ChunkCache(file = Path.of(PathManager.getSystemPath(), "md-translator", "cache.json"))

    override fun getState() = state
    override fun loadState(s: State) { state = s }

    var provider: Provider
        get() = Provider.parse(state.provider)
        set(v) { state.provider = v.name }

    /** Stored value, or "" if none. */
    fun field(p: Provider, id: String): String =
        state.fields["${p.name}.$id"]?.takeIf { it.isNotBlank() }
            ?: if (p == Provider.OPENAI) when (id) { "baseUrl" -> state.baseUrl; "model" -> state.model; else -> "" } else ""

    fun setField(p: Provider, id: String, value: String) { state.fields["${p.name}.$id"] = value.trim() }

    /** Config for the active provider without its API key (read that off the EDT with [apiKey]). */
    fun activeConfig(): ProviderConfig {
        val p = provider
        return ProviderConfig(p, p.fields.associate { it.id to field(p, it.id) }, "")
    }

    private fun attrs(p: Provider) = CredentialAttributes(generateServiceName("MdTranslator", p.credentialName))

    /** Hits the OS keychain: call off the EDT. */
    fun apiKey(p: Provider): String = PasswordSafe.instance.getPassword(attrs(p)).orEmpty()

    fun setApiKey(p: Provider, key: String) {
        PasswordSafe.instance.set(attrs(p), if (key.isBlank()) null else Credentials("apiKey", key))
    }

    companion object {
        fun get(): MdTranslatorSettings = service()
    }
}
