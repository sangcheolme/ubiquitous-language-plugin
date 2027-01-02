# Privacy Policy

[한국어](privacy-policy.ko.md)

Last updated: January 2, 2027

This policy describes what the Ubiquitous Language plugin for JetBrains IDEs does with your data.

**The plugin has no server and no analytics. Its developers receive nothing from your computer.** Data leaves your computer only in the two cases below, and it goes directly to a service you chose.

## 1. Code and terms sent to an AI service

The plugin runs the Claude Code or Codex CLI that you installed and signed in to. The CLI sends the following content to its provider, under the terms and settings of your own account.

| Feature | What is sent | When |
| --- | --- | --- |
| Name suggestions | The glossary, your naming rules, the file name, the target's current name or your description, and about 2,000 characters of code on each side of the target | After you agree the first time you use it |
| AI suggestions in Rename | The same content | Only if you turn it on. It is off by default |
| AI suggestions when extracting code | The same content | Only if you turn it on. It is off by default |
| Find Terms in Project | Names and comments collected from the code, and part of the glossary | Each time, after showing you the exact content |
| Apply a changed term to code | Files that contain the old term | Each time, after you confirm the number of files |

If a glossary has more than 200 terms, only related terms are sent. Files whose names suggest that they hold secrets, such as `.env`, certificates and `credentials.json`, are never sent. This check uses file names, so it cannot detect a password written in ordinary code. When whole files are sent to apply a changed term, you see every file first and can leave files out. Files that seem to hold a password or key are not selected.

How the provider uses and keeps this content is described in its own policy: [Anthropic](https://www.anthropic.com/legal/privacy) or [OpenAI](https://openai.com/policies/privacy-policy/).

If you start the CLI ahead of time (a setting that can be turned off), nothing is sent until you ask for a suggestion.

## 2. Glossaries kept in another service

If you link the glossary to Google Sheets or Notion, the plugin reads and saves the table you selected by calling that service directly. Terms, descriptions and other columns of the table are exchanged with the service. The plugin does not send this data anywhere else, except that terms are part of the AI requests described above.

- **Google Sheets:** you sign in with Google in the browser and pick a sheet. The plugin asks only for access to the files you pick (`drive.file`). It reads the tab you choose and writes the changes you make in the IDE. The terms are kept in the glossary file of your project, and the sign-in is kept in the IDE's password storage. You can also remove the access in your [Google Account](https://myaccount.google.com/connections).
- **Notion:** you enter an API token.
- **Confluence:** (experimental and hidden by default) you enter an API token, your account email and your site.

The plugin's use of information received from Google APIs adheres to the [Google API Services User Data Policy](https://developers.google.com/terms/api-services-user-data-policy), including the Limited Use requirements. Data from Google Sheets reaches an AI service only as glossary terms in a request that you start.

## 3. What is stored on your computer

| Data | Where | How to delete it |
| --- | --- | --- |
| API tokens, Google sign-in, Confluence email and site | The IDE's password storage | Sign out in **Settings > Tools > Ubiquitous Language > Glossary** |
| Settings, including the path of the CLI and the services you agreed to send code to | The IDE's settings folder. They are not included in settings sync | Delete `ubiquitousLanguageAi.xml` |
| Number of tokens used per feature and day. Code and terms are not recorded | The IDE's settings folder | **Clear Usage** in **Token Usage** |
| The glossary | A Markdown file in your project | Delete the file |

Temporary copies made for an AI request are deleted when the request ends.

The plugin does not store your AI account credentials. The CLI manages its own sign-in.

## 4. Changes and contact

Changes to this policy are published in this file, and its history is public in the repository. For questions or requests, [open an issue](https://github.com/sangcheolme/ubiquitous-language-plugin/issues). Do not include personal information in an issue.
