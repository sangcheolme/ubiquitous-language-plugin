# Ubiquitous Language

A JetBrains IDE plugin that names code with your team's shared terms. You keep a glossary, and the plugin suggests class, method and variable names that follow it.

JetBrains IDE에서 팀의 용어 사전에 맞는 이름을 추천하는 플러그인입니다. [한국어 안내](user-guide.ko.md)

![Name suggestions based on the glossary](images/name-suggestions.png)

## What it does

- **Suggests names** for classes, methods and variables from your glossary, and renames all usages.
- **Proposes missing terms** for you to review.
- **Manages the glossary** in the IDE: search, edit, import, export and history.
- **Links to Google Sheets or Notion**, so that people who do not write code can edit terms too.

## How it uses Google Sheets

Linking a sheet is optional. You sign in with Google and pick one spreadsheet. The plugin reads the terms in it to show them in the IDE and to suggest names, and saves the terms you edit back to it. It can open only the files you pick. When you ask for a name, terms are sent to the AI service you chose. The plugin has no server, so nothing is sent to its developer. The [privacy policy](privacy-policy.md) has the details.

## More

- [Privacy policy](privacy-policy.md) · [개인정보 처리방침](privacy-policy.ko.md)
- [User guide](user-guide.md) · [사용 가이드](user-guide.ko.md)
- [Source code and support](https://github.com/sangcheolme/ubiquitous-language-plugin)

This is an independent plugin. It is not made or endorsed by JetBrains, Google, Notion, Anthropic or OpenAI.
