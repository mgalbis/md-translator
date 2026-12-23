# MdTranslator

[![CI](https://github.com/mgalbis/md-translator/actions/workflows/ci.yml/badge.svg)](https://github.com/mgalbis/md-translator/actions/workflows/ci.yml)
[![CodeQL](https://github.com/mgalbis/md-translator/actions/workflows/codeql.yml/badge.svg)](https://github.com/mgalbis/md-translator/actions/workflows/codeql.yml)
[![Coverage](https://codecov.io/gh/mgalbis/md-translator/graph/badge.svg)](https://codecov.io/gh/mgalbis/md-translator)
[![Release](https://img.shields.io/github/v/release/mgalbis/md-translator?display_name=tag&sort=semver)](https://github.com/mgalbis/md-translator/releases/latest)
[![License: MIT](https://img.shields.io/github/license/mgalbis/md-translator)](LICENSE)
[![IntelliJ Platform](https://img.shields.io/badge/IntelliJ%20Platform-2024.3%2B-blue?logo=intellijidea)](https://plugins.jetbrains.com/docs/intellij/welcome.html)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org/)

<!-- Plugin description -->
JetBrains IDE plugin that adds a **Translated Preview** tab to Markdown files, translating them with the
provider of your choice: LLMs (OpenAI-compatible, Claude, Gemini) or classic translation APIs
(Google Cloud Translation, DeepL, Azure/Microsoft Translator, LibreTranslate).

![MdTranslator](docs/images/MdTranslator.png)

## Features

- Translated Preview tab next to the editor for every `.md` / `.markdown` file, with **Translate** and **Refresh** buttons.
- **Seven providers**, one active at a time (each remembers its own settings and API key):

  | Provider | Kind | Notes |
  |---|---|---|
  | OpenAI-compatible | LLM | OpenAI, Azure OpenAI, Ollama, LM Studio, OpenRouter, vLLM... (`/chat/completions`) |
  | Anthropic (Claude) | LLM | Messages API |
  | Google Gemini | LLM | `generateContent` API |
  | Google Cloud Translation | MT | v2 (Basic) with API key |
  | DeepL | MT | Free (`:fx` keys) and Pro, endpoint picked from the key |
  | Azure Translator | MT | v3, key + optional region |
  | LibreTranslate | MT | Self-hosted or hosted |

- LLMs get the Markdown plus an instruction to keep syntax and placeholders. Classic MT engines get only the
  plain text: headings/list/quote markers and table pipes are kept out of the request, and placeholders are
  wrapped in `notranslate` spans.
- Content that must not change is never sent to the model: front matter, fenced code blocks, inline code,
  `$$ ... $$` math blocks, link destinations and bare URLs.
- Document is split at headings (and by size) so long files stay within model limits.
- If the model alters or drops a placeholder, the chunk is retried once, then left untranslated (reported in the status bar).
- Chunks are translated **in parallel** (configurable, default 4) and reassembled in order. HTTP 429/502/503/504 are retried with backoff (honours `Retry-After`).
- The **Translate** button turns into **Cancel** while running; cancelling (or closing the tab) aborts in-flight requests.
- Per-chunk LRU cache, **persisted on disk** (survives IDE restarts): after an edit only the changed chunks are translated again. **Refresh** bypasses the cache.
- API key stored in the IDE credential store (OS keychain).

## Configuration

Settings | Tools | MD Translator: pick the **Provider**, then fill in its fields and API key.

| Provider | Fields (defaults) |
|---|---|
| OpenAI-compatible | Base URL (`https://api.openai.com/v1`), Model (`gpt-4o-mini`); key optional for local servers |
| Anthropic | Base URL, Model (`claude-haiku-5-5`); key required |
| Gemini | Base URL, Model (`gemini-2.5-flash`); key required |
| Google Cloud Translation | Base URL; key required |
| DeepL | none; key required |
| Azure Translator | Endpoint, Region (empty for global resources); key required |
| LibreTranslate | URL (`https://libretranslate.com`); key optional |

Common settings: **Target language** (`es` by default; codes like `en`, `pt-BR`, `zh-CN` are mapped to each
provider's format) and **Parallel requests** (1-16, default 4; lower it if the API rate-limits you).
API keys are stored per provider in the IDE credential store. Model names are editable defaults: change them if
your account uses other ones.

## Requirements

- IntelliJ-based IDE 2024.3 or newer, with the bundled Markdown plugin.
- To build: JDK 21 (Gradle 8.7 does not run on newer JDKs).

## Limitations

- Math blocks are kept as text, not rendered.
- Output quality depends on the provider; weaker models may drop placeholders, leaving chunks untranslated.
- Classic MT engines translate text without Markdown awareness: inline emphasis (`**bold**`) and link text may come back slightly altered. LibreTranslate may ignore `notranslate`, in which case affected chunks stay untranslated. For the most faithful Markdown, prefer an LLM provider.
- The translation cache is stored unencrypted in the IDE system directory (`md-translator/cache.json`); saving settings clears it.
- Document text is sent to the selected provider: use a local model for sensitive files.

<!-- Plugin description end -->

## Build and run

```bash
export JAVA_HOME=/path/to/jdk-21     # PowerShell: $env:JAVA_HOME = "..."
./gradlew test          # unit tests
./gradlew buildPlugin   # zip in build/distributions/
./gradlew runIde        # sandbox IDE with the plugin loaded
```

Install the zip via Settings | Plugins | gear icon | *Install Plugin from Disk*.

## Project layout

```
src/main/kotlin/io/github/mgalbis/mdtranslator/
  MarkdownPreprocessor.kt              placeholder extraction / restoration
  MarkdownTranslator.kt                chunking, parallel pipeline, retries, LLM prompt
  Providers.kt                         provider list, config, factory
  OpenAiChatClient.kt                  OpenAI-compatible, Anthropic and Gemini clients
  MtClients.kt / MtChunkTranslator.kt  Google, DeepL, Azure, LibreTranslate + Markdown segmenter
  HttpSupport.kt                       cancellable HTTP with retries
  ChunkCache.kt / CancelToken.kt       disk-backed LRU cache, cancellation
  MdTranslatorSettings.kt              persisted settings + keychain
  MdTranslatorConfigurable.kt          settings page
  TranslatedPreviewFileEditor*.kt      the preview tab
src/main/resources/META-INF/           plugin.xml, icons
```

## Credits

The "md" lettering in the plugin icon is outlined from [Jost](https://github.com/indestructible-type/Jost) (SIL Open Font License 1.1).
