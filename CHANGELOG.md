# Changelog

All notable changes to this project are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and the project uses
[Semantic Versioning](https://semver.org/).

## [0.2.0] - 2026-12-28

### Added

- DeepL: each section is sent as context, so that lone words such as table cells are not translated blind.
- DeepL: the document language is detected from its longest sentences and stated in the following requests.
  The translations of those sentences are cached and reused.
- Integration tests with fake servers for every provider. Known bugs are recorded as ignored tests.

### Changed

- HTTP 500 and 529 are now retried, and `x-should-retry: false` is honoured.
- Sections with no heading or blank line are split between lines once they reach about 8,000 characters.

### Fixed

- DeepL translated short words as if they were in another language (for example, "Kind" as German for "child").
- Truncated or blocked LLM responses were shown and cached as complete translations.
- Unexpected response bodies produced internal errors such as `NullPointerException`.

Translations cached by 0.1.x with OpenAI-compatible, Claude or Gemini providers are kept, including any that were
truncated. Press **Refresh** on an affected file to translate it again.

## Earlier versions

See the [GitHub releases](https://github.com/mgalbis/md-translator/releases).

[0.2.0]: https://github.com/mgalbis/md-translator/compare/v0.1.1...v0.2.0
