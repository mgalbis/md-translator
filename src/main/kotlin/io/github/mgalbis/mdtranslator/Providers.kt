package io.github.mgalbis.mdtranslator

class FieldSpec(val id: String, val label: String, val default: String, val hint: String = "")

enum class Provider(
    val label: String,
    val keyRequired: Boolean,
    val help: String,
    val fields: List<FieldSpec>,
) {
    OPENAI(
        "OpenAI-compatible (OpenAI, Ollama, LM Studio, OpenRouter...)", false,
        "Any server exposing /chat/completions. Leave the key empty for local servers that need none.",
        listOf(
            FieldSpec("baseUrl", "Base URL", "https://api.openai.com/v1", "e.g. http://localhost:11434/v1 for Ollama"),
            FieldSpec("model", "Model", "gpt-4o-mini"),
        ),
    ),
    ANTHROPIC(
        "Anthropic (Claude)", true, "Anthropic Messages API.",
        listOf(
            FieldSpec("baseUrl", "Base URL", "https://api.anthropic.com"),
            FieldSpec("model", "Model", "claude-haiku-5-5", "A small, fast model is plenty for translation"),
        ),
    ),
    GEMINI(
        "Google Gemini", true, "Gemini API (Google AI Studio key).",
        listOf(
            FieldSpec("baseUrl", "Base URL", "https://generativelanguage.googleapis.com"),
            FieldSpec("model", "Model", "gemini-2.5-flash"),
        ),
    ),
    GOOGLE(
        "Google Cloud Translation", true, "Cloud Translation API v2 (Basic). Use an API key with the API enabled.",
        listOf(FieldSpec("baseUrl", "Base URL", "https://translation.googleapis.com")),
    ),
    DEEPL(
        "DeepL", true, "DeepL API Free or Pro. The endpoint is chosen from the key (Free keys end in :fx).",
        emptyList(),
    ),
    AZURE(
        "Azure Translator (Microsoft Translator)", true, "Azure AI Translator v3. Region is required for regional resources.",
        listOf(
            FieldSpec("endpoint", "Endpoint", "https://api.cognitive.microsofttranslator.com"),
            FieldSpec("region", "Region", "", "e.g. westeurope; leave empty for global resources"),
        ),
    ),
    LIBRETRANSLATE(
        "LibreTranslate", false, "Self-hosted or hosted LibreTranslate. The key is only needed if the server requires one.",
        listOf(FieldSpec("baseUrl", "URL", "https://libretranslate.com", "e.g. http://localhost:5000")),
    );

    override fun toString() = label

    /** Credential-store service name; OPENAI keeps the original name so earlier saved keys still work. */
    val credentialName get() = if (this == OPENAI) "apiKey" else "apiKey.$name"

    companion object {
        fun parse(name: String?) = entries.firstOrNull { it.name == name } ?: OPENAI
    }
}

/** Everything needed to build a translator. The API key is never part of cache scopes or logs. */
data class ProviderConfig(val provider: Provider, val fields: Map<String, String>, val apiKey: String) {
    fun field(id: String): String =
        fields[id]?.trim()?.takeIf { it.isNotEmpty() } ?: provider.fields.first { it.id == id }.default

    fun cacheScope() = provider.name + "\u0000" + provider.fields.joinToString("\u0000") { "${it.id}=${field(it.id)}" }
}

object ProviderFactory {
    fun create(cfg: ProviderConfig, http: HttpSupport = HttpSupport()): ChunkTranslator {
        val p = cfg.provider
        val key = cfg.apiKey.trim()
        require(!p.keyRequired || key.isNotEmpty()) { "${p.label}: API key is not configured (Settings | Tools | MD Translator)." }
        return when (p) {
            Provider.OPENAI -> LlmChunkTranslator(OpenAiChatClient(EndpointConfig(cfg.field("baseUrl"), key, cfg.field("model")), http))
            Provider.ANTHROPIC -> LlmChunkTranslator(AnthropicChatClient(cfg.field("baseUrl"), key, cfg.field("model"), http))
            Provider.GEMINI -> LlmChunkTranslator(GeminiChatClient(cfg.field("baseUrl"), key, cfg.field("model"), http))
            Provider.GOOGLE -> MtChunkTranslator(GoogleTranslateClient(cfg.field("baseUrl"), key, http))
            // No "baseUrl" setting is exposed for DeepL; the override only comes from tests.
            Provider.DEEPL -> MtChunkTranslator(DeepLClient(key, http, cfg.fields["baseUrl"]))
            Provider.AZURE -> MtChunkTranslator(AzureTranslatorClient(cfg.field("endpoint"), key, cfg.field("region"), http))
            Provider.LIBRETRANSLATE -> MtChunkTranslator(LibreTranslateClient(cfg.field("baseUrl"), key, http))
        }
    }
}
