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

## Usage

1. Open **Settings | Tools | MD Translator**, pick a **Provider**, enter its API key (and model/URL if needed) and
   the **Target language** (`es` by default; codes like `en`, `pt-BR`, `zh-CN` are accepted).
2. Open any `.md` / `.markdown` file and switch to the **Translated Preview** tab next to the editor.
3. Click **Translate**. Click **Cancel** to abort, or **Refresh** to translate again ignoring the cache.

The original file is never modified: the translation is only shown in the preview tab.

## Providers

One is active at a time; each keeps its own settings and API key (stored in the IDE credential store).

| Provider | Kind | Settings (defaults) | Key |
|---|---|---|---|
| OpenAI-compatible | LLM | Base URL (`https://api.openai.com/v1`), Model (`gpt-4o-mini`). Works with Azure OpenAI, Ollama, LM Studio, OpenRouter, vLLM... | optional for local servers |
| Anthropic (Claude) | LLM | Base URL, Model (`claude-haiku-5-5`) | required |
| Google Gemini | LLM | Base URL, Model (`gemini-2.5-flash`) | required |
| Google Cloud Translation | MT | Base URL (v2 Basic) | required |
| DeepL | MT | none (Free `:fx` and Pro keys detected automatically) | required |
| Azure Translator | MT | Endpoint, Region (empty for global resources) | required |
| LibreTranslate | MT | URL (`https://libretranslate.com`) | optional |

Model names are editable: change them if your account uses other ones. **Parallel requests** (1-16, default 4)
sets how many chunks are translated at once; lower it if the API rate-limits you.

## How it works

- The document is split at headings (and by size) into chunks that are translated in parallel and reassembled in order.
- Content that must not change is never sent to the provider: front matter, fenced code blocks, inline code,
  `$$ ... $$` math blocks, link destinations and bare URLs. LLMs receive the Markdown with placeholders in their
  place; classic MT engines receive only the text to translate.
- DeepL also receives each section as context (not translated or billed). To find the document language, its longest
  sentences are translated first; those translations are reused and the detected language is sent with the rest.
  A document with no long sentence costs up to about 500 extra characters for the detection.
- If a placeholder comes back altered, the chunk is retried once and then left untranslated (shown in the status bar).
  A response cut short or blocked by the model also leaves the chunk untranslated, and is not cached.
- Transient HTTP errors (429/500/502/503/504/529) are retried with backoff.
- Translations are cached per chunk on disk, so after an edit only the changed chunks are translated again.

## Requirements

- IntelliJ-based IDE 2024.3 or newer, with the bundled Markdown plugin.

## Limitations and privacy

- Document text is sent to the selected provider: use a local model (e.g. Ollama) for sensitive files.
- Output quality depends on the provider. Weaker LLMs may drop placeholders, leaving chunks untranslated.
- Classic MT engines are not Markdown-aware: emphasis and link text may come back slightly altered. For the most
  faithful result, prefer an LLM.
- Math blocks are kept as text, not rendered.
- The translation cache is stored unencrypted in the IDE system directory (`md-translator/cache.json`); saving
  settings clears it.

<!-- Plugin description end -->

## Build and run

Requires JDK 21 (Gradle 8.7 does not run on newer JDKs).

```bash
export JAVA_HOME=/path/to/jdk-21     # PowerShell: $env:JAVA_HOME = "..."
./gradlew test          # unit tests
./gradlew buildPlugin   # zip in build/distributions/
./gradlew runIde        # sandbox IDE with the plugin loaded
```

Install the zip via Settings | Plugins | gear icon | *Install Plugin from Disk*.

