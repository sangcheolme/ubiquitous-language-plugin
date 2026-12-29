# Contributing

Bug reports and pull requests are welcome. For a larger change, please open an issue first.

## Build and test

JDK 25 is required. If the IDE at `localIdePath` in `gradle.properties` exists, the build uses it. Otherwise it downloads `ideVersion`.

```bash
./gradlew runIde                   # run in a sandbox IDE
./gradlew test                     # tests
LIVE_AI=1 ./gradlew test           # also call the signed-in Claude and Codex accounts
./gradlew buildPlugin verifyPlugin # zip in build/distributions, compatibility check
```

`LIVE_AI=1` uses the allowance of your own account. The other tests use fake CLIs and servers and need no account.

## Structure

The code is in `src/main/java/io/github/ubiquitous`.

| Package | Responsibility |
| --- | --- |
| `action` | The name suggestion action, and applying a name |
| `rename` | Names added to the IDE's Rename list |
| `ai` | Running the Claude Code and Codex CLIs, prompts, token usage |
| `glossary` | Reading and writing the Markdown glossary, finding related terms, naming rules |
| `source` | Glossaries kept outside the project: Notion, Confluence, Google Sheets |
| `history` | Who changed a term and when, read from version control |
| `discover` | Drafting a first glossary from the code |
| `replace` | Applying a changed term to the project |
| `usage` | Finding terms in code, and descriptions on hover |
| `exchange` | Importing and exporting Excel, CSV and TSV |
| `mcp` | Tools for coding agents on the IDE's MCP server |
| `ui`, `settings` | Tool window, dialogs and settings pages |

A name suggestion starts in `SuggestNamesAction`. `GlossaryService` provides the glossary, `Glossary.relevant` picks the terms to send, `AiClient` asks the CLI, and `NamingTarget` applies the chosen name.

## Conventions

- Write code, comments and test names in English. Test data may be in any language, because glossaries can be.
- Comment why the code is the way it is, not what it does.
- Put UI text in both `UbiquitousBundle.properties` (English) and `UbiquitousBundle_ko.properties` (Korean). A test checks that the keys match. The tests run with the Korean UI.
- Keep lines within 140 characters.
- Only use public IDE APIs. `verifyPlugin` fails on internal and deprecated ones.
- Anything new that is sent to an AI needs the user's consent first, and must leave out the files in `ProjectFiles.isSecret`.

## Adding a glossary source

Implement [`GlossarySource`](src/main/java/io/github/ubiquitous/source/GlossarySource.java) and register it as a `glossarySource` extension in `plugin.xml`. Its Javadoc describes what an implementation has to do. Conflicts, the copy in the glossary file and the UI are handled by shared code. `NotionSource` and its test, which runs against a fake server, are a complete example.

Override `experimental()` to return `true` until the source has been tried with a real account. It is then hidden unless the registry key `ubiquitous.language.experimental.sources` is on.

## Google Sheets

Google Sheets needs a Google app. The default build does not include one and does not offer Google Sheets as a source. To build with an app:

1. In Google Cloud, enable the Sheets API and the Picker API and create an OAuth client of the type "Desktop app".
2. Create `google-oauth.properties` in the repository root with `clientId` and `clientSecret`. Never commit this file.
3. Build with `./gradlew buildPlugin -PgoogleApp`. `scripts/sign.sh` does this for releases.

## Releasing

For maintainers:

1. Update the version in `build.gradle.kts` and `change-notes` in `plugin.xml`. The plugin ID cannot change once it is published.
2. Run `./gradlew test verifyPlugin`, then `scripts/sign.sh`. The first run creates a signing key in `~/.config/ubiquitous-language-signing`, outside the repository. The result is `build/distributions/*-signed.zip`.
3. Upload the first version on the JetBrains Marketplace website. Later versions can be published with `PUBLISH_TOKEN` and `./gradlew publishPlugin`.

Keep certificates, keys and tokens out of the repository.
