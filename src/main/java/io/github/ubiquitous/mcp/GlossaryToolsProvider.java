package io.github.ubiquitous.mcp;

import io.github.ubiquitous.Texts;
import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.intellij.mcpserver.McpCallInfoKt;
import com.intellij.mcpserver.McpTool;
import com.intellij.mcpserver.McpToolCallResult;
import com.intellij.mcpserver.McpToolCategory;
import com.intellij.mcpserver.McpToolDescriptor;
import com.intellij.mcpserver.McpToolSchema;
import com.intellij.mcpserver.McpToolsProvider;
import com.intellij.openapi.project.Project;
import io.github.ubiquitous.ui.AgentChangeDialog;
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations;
import kotlin.coroutines.Continuation;
import kotlinx.coroutines.BuildersKt;
import kotlinx.coroutines.Dispatchers;
import kotlinx.serialization.json.Json;
import kotlinx.serialization.json.JsonObject;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Adds glossary tools to the IDE's MCP server. Loaded only when the MCP Server plugin is enabled. */
public final class GlossaryToolsProvider implements McpToolsProvider {

    private static final String CLASS = GlossaryToolsProvider.class.getName();
    private static final McpToolCategory CATEGORY = new McpToolCategory("GlossaryTools", CLASS, false, true,
            Texts.get("mcp.category"), Texts.get("mcp.category.description"));
    private static final String PROJECT_PATH = """
            "projectPath":{"type":"string","description":"The project path. Pass this value ALWAYS if you are aware of it. \
            If you know only the current working directory, use it as the project path."}""";

    private static final String TERM_FIELDS = """
            "word":{"type":"string","description":"The term in the language the team uses."},\
            "code":{"type":"string","description":"Its English name in PascalCase, usable as a class name. For a verb, the verb in lower \
            case."},\
            "description":{"type":"string","description":"One sentence in the language of word. Do not guess business rules."},\
            "type":{"type":"string","description":"The kind of concept, such as entity, attribute, state, action or verb. Reuse the words \
            in brackets from find_glossary_terms."},\
            "abbreviation":{"type":"string","description":"The only short form allowed in names, if the team has one."}""";
    private static final String SAVES = """
            The user reviews it in a dialog in the IDE before it is saved, so this waits for them. \
            If the call times out, the review may still be open: call find_glossary_terms before you send the same terms again. \
            Never edit the glossary file directly: it may be a copy of a Google Sheet, a Confluence page or a Notion database, \
            and this tool saves to the original.""";

    /** The input of find_glossary_terms. */
    record Arguments(String text) {
    }

    private interface Answer {
        /** The message of an IOException is returned to the agent as an error. */
        String of(Project project, String json) throws IOException;
    }

    private static final List<McpTool> TOOLS = List.of(
            new Tool("find_glossary_terms", Texts.get("mcp.find"), """
                    Looks up the project's ubiquitous language glossary and the team's naming rules. ALWAYS call this \
                    before you name or rename a class, method, field, variable, table or API path that stands for a business concept. \
                    The glossary decides which English word the team uses, and it often differs from a literal translation.""",
                    Texts.get("mcp.find.description"), """
                    {"text":{"type":"string","description":"What the code is about: the user's request, comments, \
                    current names. Keep the original words in their language and add synonyms if you can."},""" + PROJECT_PATH + "}",
                    "text", true, (project, json) -> {
                String text = new Gson().fromJson(json, Arguments.class).text;
                return GlossaryTools.find(project, text == null ? "" : text);
            }),
            new Tool("add_glossary_terms", Texts.get("mcp.add"), """
                    Adds new terms to the project's ubiquitous language glossary. Use it when the user asks to register a term \
                    or agrees to one you proposed. Call find_glossary_terms first and do not add synonyms of existing terms. \
                    Put all terms in one call. """ + SAVES,
                    Texts.get("mcp.add.description"), "{\"terms\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{"
                    + TERM_FIELDS + "},\"required\":[\"word\",\"code\",\"description\"]}}," + PROJECT_PATH + "}",
                    "terms", false, (project, json) -> GlossaryEdits.add(project,
                    new Gson().fromJson(json, GlossaryEdits.Addition.class), AgentChangeDialog::ask)),
            new Tool("update_glossary_term", Texts.get("mcp.update"), """
                    Changes one existing term of the project's ubiquitous language glossary. Use it only when the user asks. \
                    Pass only the fields to change, with their new values. It does not change the code and cannot delete terms. """ + SAVES,
                    Texts.get("mcp.update.description"),
                    "{\"term\":{\"type\":\"string\",\"description\":\"The current word or code name of the term to change.\"},"
                    + TERM_FIELDS + "," + PROJECT_PATH + "}",
                    "term", false, (project, json) -> GlossaryEdits.update(project,
                    new Gson().fromJson(json, GlossaryEdits.Update.class), AgentChangeDialog::ask)));

    @Override
    public @NotNull List<McpTool> getTools() {
        return TOOLS;
    }

    private record Tool(McpToolDescriptor getDescriptor, Answer answer) implements McpTool {

        Tool(String name, String title, String description, String displayDescription, String properties,
             String required, boolean readOnly, Answer answer) {
            this(new McpToolDescriptor(name, title, description, displayDescription, CATEGORY, CLASS + "." + name,
                    new McpToolSchema((JsonObject) Json.Default.parseToJsonElement(properties), Set.of(required),
                            Map.of(), McpToolSchema.DEFAULT_DEFINITIONS_PATH),
                    null, new ToolAnnotations(title, readOnly, !readOnly, readOnly, !readOnly)), answer);
        }

        /** This may read the source and wait for approval, so it runs on a thread that is allowed to block. */
        @Override
        public Object call(@NotNull JsonObject json, @NotNull Continuation<? super McpToolCallResult> continuation) {
            Project project = McpCallInfoKt.getProject(continuation.getContext());
            return BuildersKt.withContext(Dispatchers.getIO(), (scope, next) -> {
                try {
                    return McpToolCallResult.Companion.text(answer.of(project, json.toString()), null);
                } catch (IOException | JsonParseException e) {
                    return McpToolCallResult.Companion.error(String.valueOf(e.getMessage()), null);
                }
            }, continuation);
        }
    }
}
