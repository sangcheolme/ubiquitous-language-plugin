# Ubiquitous Language

[한국어](README.ko.md)

A JetBrains IDE plugin that names code with your team's shared terms. You keep a glossary in the project, and the plugin suggests class, method and variable names that follow it. Concepts missing from the glossary are proposed as new terms.

![Name suggestions based on the glossary](docs/images/name-suggestions.png)

- [User guide](docs/user-guide.md)
- [Privacy policy](docs/privacy-policy.md)
- License: [Apache 2.0](LICENSE)

## Requirements

- A JetBrains IDE, version 2026.3 or later
- For AI features, the Claude Code or Codex CLI installed and signed in on your computer. The plugin runs that CLI and uses your account's allowance. If an API key is set in your environment, the CLI may use it instead.

Managing terms, looking up meanings, finding usages and the glossary names in Rename work without AI.

## What it does

- **Name suggestions (`Alt+Shift+U`, `⌥⇧U` on macOS):** on a name, applying a suggestion also renames all usages. On a selected description or an empty spot, it inserts the name.
- **Rename (`Shift+F6`):** names made from the glossary appear below the IDE's own suggestions. AI suggestions there are off until you turn them on.
- **Glossary window:** search, edit, import and export terms, see who changed a term and why, and find the code that uses it.
- **First glossary:** drafts terms from names and comments in the code. You review what is sent and which terms are added.
- **Changed terms:** AI edits a temporary copy of the affected files. Nothing in the project changes until you apply the result.
- **Naming rules:** rules such as "API response classes end with Response" are kept in the glossary file and sent with each request.
- **Notion:** a Notion database can be the source of the glossary, with the project file as its copy.
- **Coding agents:** the IDE's MCP server gets the tools `find_glossary_terms`, `add_glossary_terms` and `update_glossary_term`. Changes are saved only after you approve them in the IDE.

The first time you ask for a suggestion, the plugin shows what it will send and asks for your agreement.

## Glossary file

The plugin reads `glossary.md` in the project root or in `docs`. Any Markdown table with columns for the term and its code name works.

```markdown
## Naming Rules
- API response classes end with Response

## Terms

| Term | Code | Description | Type |
| --- | --- | --- | --- |
| Customer | Party | A company that places orders | Entity |
| Sales order | | A confirmed purchase | Entity |
| Look up | find | Looks for something that may not exist | Verb |
```

## Development

```bash
./gradlew runIde                   # run in a sandbox IDE
./gradlew test                     # tests
LIVE_AI=1 ./gradlew test           # also call the signed-in Claude account
./gradlew buildPlugin verifyPlugin # zip in build/distributions, compatibility check
```

JDK 25 is required. If the IDE at `localIdePath` in `gradle.properties` exists, the build uses it. Otherwise it downloads `ideVersion`.

Code comments and most developer notes are in Korean. See [README.ko.md](README.ko.md) for the internal design, and for how to build with the Google app and release a signed version.

This is an independent project. It is not made or endorsed by Anthropic, OpenAI, Notion, Google or Atlassian.
