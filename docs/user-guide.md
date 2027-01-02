# Ubiquitous Language User Guide

[한국어](user-guide.ko.md)

Ubiquitous Language suggests names for classes, methods and fields from a glossary your team agrees on.
If the glossary says `Customer = Party`, everyone gets `Party`, not `Client` or `Account`.

- [Get started](#get-started)
- [Get name suggestions](#get-name-suggestions)
- [Manage the glossary](#manage-the-glossary)
- [Glossary file format](#glossary-file-format)
- [Work as a team](#work-as-a-team)
- [Use it with coding agents](#use-it-with-coding-agents)
- [What is sent to AI](#what-is-sent-to-ai)
- [Troubleshooting](#troubleshooting)

## Get started

**What you need**

- A JetBrains IDE, version 2026.3 or later
- For AI features, the Claude Code or Codex CLI signed in from your terminal. On macOS, the Codex inside the ChatGPT app works too. Requests use your account's allowance. If an API key is set in an environment variable, the CLI may use that key and API charges may apply. The settings page tells you when this is the case.

Managing terms, looking up meanings, finding usages and the glossary names in **Rename** work without AI.

**Create your first glossary**

Open the **Glossary** window on the right side of the IDE and choose what fits.

| Your situation | What to do |
| --- | --- |
| The project already has code | **Find Terms in Project** drafts terms with AI. You keep the ones you need. |
| Terms are in Excel or CSV | **Import from File** |
| Terms are in Google Sheets | [Link the sheet](#use-google-sheets-as-the-source) |
| Terms are in Notion | [Link the Notion database](#use-notion-as-the-source) |
| You are starting from nothing | **Add Term** |

The first term you add creates `glossary.md` in the project root. Commit the file to share the glossary with your team.

To use Codex instead of Claude Code, change the AI in **Settings > Tools > Ubiquitous Language**.

## Get name suggestions

Press `Alt+Shift+U` (`⌥⇧U` on macOS), or right-click in the editor and choose **Suggest Names from Glossary**. The NetBeans keymap already uses this shortcut, so assign another one there.

The first time, the plugin shows what it sends and to which AI, and asks for your agreement. It asks again if you switch to another AI.

| Where the caret is | Result |
| --- | --- |
| On a name | The name you choose replaces the declaration and all usages. |
| On selected text such as `cancels an order that has not shipped` | The text is replaced with the name. |
| On a word the IDE cannot resolve, such as a method you have not written yet | The word is selected and replaced with the name. Other places that use it stay as they are. |
| On an empty spot | You type a description, and the name is inserted. |

Names appear first. Reasons and proposed terms follow a moment later, and you can choose a name without waiting for them.

Concepts missing from the glossary are listed at the bottom. Edit them if needed and click **Add to Glossary**. **Applying a name does not add terms.**

### Choose in Rename

Run **Rename** (`Shift+F6`) as usual. Names made from the glossary appear below the IDE's suggestions.
You can also get AI suggestions in this list. The plugin asks the first time, and you can change it later in the settings. When it is on, every **Rename** uses your account's allowance.

If an AI suggestion you pick contains words missing from the glossary, a notification tells you after the rename. Click **Add to Glossary**, or **Draft Terms with AI** if the terms have not been drafted yet. The AI is asked only when you click it. Each word is reported once until you restart the IDE, and names you type yourself are not checked.

### Choose when extracting code

When you extract a variable, constant, field, parameter or method, the same names appear in the list where you enter the new name. Names made from the glossary need no AI. AI suggestions have their own setting, **Get AI suggestions when extracting code**, because code is extracted far more often than it is renamed. The plugin asks the first time.

Refactorings that ask for a name in a dialog, such as **Extract Interface**, do not show these names. Run **Suggest Names from Glossary** or **Rename** on the result instead.

### Look up a term in code

Hover over a name to see the meaning of the terms in it. If the name has a warning or an error, the IDE shows that message instead.

## Manage the glossary

Everything is in the **Glossary** window. Hover over a button to see its name.

| To do this | Use |
| --- | --- |
| Edit a value | Double-click the cell. Edit long values in **Details** below the table. |
| See every value and who edited the term | Click the term. |
| Write the team's naming rules | [**Naming Rules**](#write-naming-rules) |
| See the code that uses a term | Select the term and click **Find Names Using Term**. |
| Find terms that are not used | **Show Only Terms Missing from Code** |
| See when, by whom and why a term changed | **Term History** |
| Save as Excel or CSV | **Export to File** |

Authors and history come from your commits, so they appear only after you commit the glossary file.

### Apply a changed term to the code

If the old term still appears in the code after you edit a term, the plugin asks whether to update the code with AI.

- **Update with AI:** Choose the files to send. Files that seem to hold a password or key are not selected. Files you leave out keep the old term, and the result lists them. AI edits a temporary copy. Compare the changes and apply them. The project does not change before that. If you undo the change in the code, a notification offers to change the glossary back too.
- **Glossary Only:** the code is left as it is.

Before you apply, check the list of places where the old term remains without an explanation. AI may have missed them.
If the old term appears in more than 100 files, only the glossary changes. The plugin does not ask for terms whose type is `Verb`.

### Write naming rules

Some rules are not terms, such as `API response classes end with Response`. Click **Naming Rules** and write one rule per line. AI follows them when it suggests names.

- Write only what your team has decided. AI chooses the rest.
- For the code name of a term, the glossary comes before the rules.
- The limit is 2,000 characters. The rules are sent with every request, so shorter is better.
- Glossary names in **Rename** do not use the rules.

### Find terms in the project

The plugin collects candidates from names and comments, and AI drafts terms and descriptions. It shows what it will send first, so check that the comments contain nothing sensitive.
AI does not know your business. Check each draft. Only the terms you select are added.

### Import from Excel or CSV

`.xlsx`, `.csv` and `.tsv` files are supported. Choose the glossary column for each column in the file, and preview what will be added or changed.
To update existing terms, turn on **Update existing terms with the values in the file**. Empty cells never erase existing values.

In exported CSV files, values that start with `=`, `+`, `-` or `@` get a leading `'` so that Excel does not run them as formulas. Importing the file with this plugin restores the original values.

## Glossary file format

The glossary is a Markdown table. You can edit it by hand, and write anything you like outside the table.

```markdown
## Naming Rules
- API response classes end with Response

## Terms

| Term | Code | Description | Type | Abbreviation |
| --- | --- | --- | --- | --- |
| Customer | Party | A company that places orders | Entity | |
| Quantity | Quantity | Number of items ordered | Attribute | qty |
| Look up | find | Looks for something that may not exist | Verb | |
```

| Column | Use |
| --- | --- |
| Term | Required. |
| Code | The English name used in code. If the table has a description column, you can leave it out for English terms (`Sales order` → `SalesOrder`). |
| Description | Worth writing, because it is what tells similar terms apart. |
| Type | Terms marked `Verb` are the verbs your team uses in method names. Say when to use each one in its description. |
| Abbreviation | A short form your team allows. |

You can add other columns. They are not sent to AI for name suggestions.

**Location:** the plugin looks for `glossary.md` in the project root, then in `docs`. To use another `.md` file, set its path in **Settings > Tools > Ubiquitous Language > Glossary**.

## Work as a team

### Keep the glossary in the project (default)

Commit `glossary.md` with the code. Term changes can be reviewed like code and keep their history.

### Use Google Sheets as the source

If people other than developers edit terms, a Google sheet can be the source. Edits in the IDE are saved to the sheet, and the file in the project becomes a copy.

1. In **Settings > Tools > Ubiquitous Language > Glossary**, choose **Google Sheets** as the source and click **Select Table…**.
2. Sign in to Google in the browser and pick the sheet. The plugin can open only the files you pick here.
3. Click **Apply**. The source does not change before that.

The sheet needs a table with titles for the term and the code name, such as `Term` and `Code`.

- **The terms in the file are replaced with those in the sheet.** If anything in the file would be lost, the plugin lists it and asks first. Terms that are only in the file can be uploaded. If a term differs, the sheet wins.
- Click **Refresh** to get changes made in the sheet. Do not edit the copy by hand.
- Naming rules are saved in the file, not in the sheet.
- If someone moves rows while you save, the plugin cancels the save or warns you to check the sheet. Earlier contents are in the version history of the sheet.
- The history in the IDE comes from commits of the copy. Its dates and authors are those of the commits, and several edits between two commits appear as one. To see who edited the sheet, check its version history.
- If the copy conflicts when you merge branches, keep either side of the table, resolve the conflict, and click **Refresh**. If naming rules or other text conflict, keep the side you need.
- Each person signs in and picks the sheet once on each computer. Only one Google account can be used at a time.
- If your company blocks external apps, ask the administrator to allow this one.
- To go back, choose **Project file** as the source. The current terms stay in the file.

### Use Notion as the source

If people other than developers edit terms, a Notion database can be the source. Edits in the IDE are saved to Notion, and the file in the project becomes a copy. Simple tables inside a page are not supported.

1. Copy the link of the database from its `•••` menu.
2. In **Settings > Tools > Ubiquitous Language > Glossary**, choose **Notion** as the source, click **Select Table…** and paste the link.
3. In the sign-in window, open the link to create an API token in Notion, and enter a personal access token. If you use the token of a connection, add that connection to the database from its `•••` menu.
4. Click **Apply**. The source does not change before that.

The database needs properties for the term and the code name, such as `Term` and `Code`.

**When you link**

- **The terms in the file are replaced with those in Notion.** If anything in the file would be lost, the plugin lists it and asks first. Terms that are only in the file can be uploaded. If a term differs, Notion wins.
- To go back, choose **Project file** as the source. The current terms stay in the file.

**After you link**

- Click **Refresh** to get changes made in Notion.
- Do not edit the copy by hand. Those edits are lost when it is replaced.
- Naming rules are saved in the file, not in Notion, and refreshing keeps them.
- Deleted terms go to the trash in Notion.
- The history in the IDE comes from commits of the copy. Its dates and authors are those of the commits, and several edits between two commits appear as one. To see who edited Notion, check the page history there.
- If the copy conflicts when you merge branches, keep either side of the table, resolve the conflict, and click **Refresh**. If naming rules or other text conflict, keep the side you need.
- Notion saves each row separately. If saving fails partway, the plugin undoes the rows it already saved, and tells you if it cannot.
- Columns such as people and automatic IDs are read-only. Formulas, edit times and relations are not imported.
- Databases with more than 10,000 terms are not supported.

Sign in once on each computer. You can sign in to several accounts, and the plugin uses the one that can open the database.

## Use it with coding agents

Agents such as Claude Code and Codex can use the same glossary.

1. Turn on **Settings > Tools > MCP Server** and connect the agent. This is needed for agents that run outside the IDE.
2. In the **Glossary** window, click **Add Agent Instructions** to add instructions to `CLAUDE.md` or `AGENTS.md`. Without them, agents rarely look at the glossary.

Agents also receive your naming rules when they look up terms.
When an agent wants to add or edit terms, the IDE shows the changes and saves only the rows you approve. Agents cannot delete terms.

## What is sent to AI

Content is sent only when you use the features below, and only to the AI you selected. Nothing is sent to the developers of the plugin. See the [privacy policy](privacy-policy.md).

| Feature | What is sent |
| --- | --- |
| Name suggestions, and **Rename** and extracted code with AI suggestions on | The glossary, the naming rules, the file name, and about 2,000 characters of code on each side of the target. If the glossary has more than 200 terms, only related ones are sent. |
| Find Terms in Project | Names and comments collected from the code, and part of the glossary. You see all of it first. |
| Applying a changed term | Files that contain the old term. You see the number of files and an estimate of the tokens first. |

Files whose names suggest secrets, such as `.env`, certificates, `credentials.json` and `secrets.yml`, are not sent. The check uses file names, so it cannot detect a password written in ordinary code. Before whole files are sent for **Update with AI**, you see the full list. Files that seem to hold a password or key are not selected.

The tokens used appear in the suggestion window and in **Settings > Tools > Ubiquitous Language > Token Usage**.

## Troubleshooting

| Problem | Solution |
| --- | --- |
| The CLI is not found | Check that `claude` or `codex` runs in your terminal and is signed in. If it is still not found, enter its path in the settings. |
| Some rows are skipped | The term or the code name is empty. Open the file and fill it in. |
| The glossary looks empty | Check that the table has columns for the term and the code name. Tables inside code blocks are ignored. |
| Notion does not accept the token | Check that the token has not expired, then click **Refresh** and enter a new one. |
| The Notion database is not found | Check that you can open it. If you use a connection's token, add the connection to the database. |
| **Rename** or extracted code has no AI suggestions | Check that they are turned on, and that the project has a glossary file. |
| The history is empty | Commit the glossary file, and check out the branch that has the change. |
| A `claude` process uses memory | It is started ahead of time to make suggestions faster. Turn off **Start Claude Code ahead of time** in the settings. |
| The plugin is in another language | Change the language in **Settings > Tools > Ubiquitous Language**. |
