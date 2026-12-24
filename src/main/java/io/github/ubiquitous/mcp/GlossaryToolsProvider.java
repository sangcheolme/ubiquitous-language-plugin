package io.github.ubiquitous.mcp;

import io.github.ubiquitous.Texts;
import com.google.gson.Gson;
import com.intellij.mcpserver.McpCallInfoKt;
import com.intellij.mcpserver.McpTool;
import com.intellij.mcpserver.McpToolCallResult;
import com.intellij.mcpserver.McpToolCategory;
import com.intellij.mcpserver.McpToolDescriptor;
import com.intellij.mcpserver.McpToolSchema;
import com.intellij.mcpserver.McpToolsProvider;
import com.intellij.openapi.project.Project;
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations;
import kotlin.coroutines.Continuation;
import kotlinx.serialization.json.Json;
import kotlinx.serialization.json.JsonObject;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/** IDE의 MCP 서버에 용어 사전 도구를 더한다. MCP 서버 플러그인이 켜져 있을 때만 로드된다. */
public final class GlossaryToolsProvider implements McpToolsProvider {

    private static final String CLASS = GlossaryToolsProvider.class.getName();
    private static final McpToolCategory CATEGORY = new McpToolCategory("GlossaryTools", CLASS, false, true,
            Texts.get("mcp.category"), Texts.get("mcp.category.description"));
    private static final String PROJECT_PATH = """
            "projectPath":{"type":"string","description":"The project path. Pass this value ALWAYS if you are aware of it. \
            If you know only the current working directory, use it as the project path."}""";

    /** 도구가 받는 값. 도구마다 필요한 것만 채워진다. */
    record Arguments(String text, List<String> names) {
    }

    private static final List<McpTool> TOOLS = List.of(
            new Tool("find_glossary_terms", Texts.get("mcp.find"), """
                    Looks up the project's ubiquitous language glossary. ALWAYS call this before you name or rename a \
                    class, method, field, variable, table or API path that stands for a business concept. \
                    The glossary decides which English word the team uses, and it often differs from a literal translation.""",
                    Texts.get("mcp.find.description"), """
                    {"text":{"type":"string","description":"What the code is about: the user's request, comments, \
                    current names. Keep the original words in their language and add synonyms if you can."},""" + PROJECT_PATH + "}",
                    "text", (project, arguments) -> GlossaryTools.find(project, arguments.text == null ? "" : arguments.text)),
            new Tool("check_names", Texts.get("mcp.check"), """
                    Checks identifiers against the project's ubiquitous language glossary and returns the preferred name \
                    for each discouraged word. Call this after you write code that introduces new names.""",
                    Texts.get("mcp.check.description"), """
                    {"names":{"type":"array","items":{"type":"string"},"description":"Identifiers to check, \
                    for example [\\"CustomerService\\",\\"findCustomer\\"]"},""" + PROJECT_PATH + "}",
                    "names", (project, arguments) -> GlossaryTools.check(project,
                            arguments.names == null ? List.of() : arguments.names)));

    @Override
    public @NotNull List<McpTool> getTools() {
        return TOOLS;
    }

    private record Tool(McpToolDescriptor getDescriptor, BiFunction<Project, Arguments, String> answer) implements McpTool {

        Tool(String name, String title, String description, String displayDescription, String properties,
             String required, BiFunction<Project, Arguments, String> answer) {
            this(new McpToolDescriptor(name, title, description, displayDescription, CATEGORY, CLASS + "." + name,
                    new McpToolSchema((JsonObject) Json.Default.parseToJsonElement(properties), Set.of(required),
                            Map.of(), McpToolSchema.DEFAULT_DEFINITIONS_PATH),
                    null, new ToolAnnotations(title, true, false, true, false)), answer);
        }

        /** 기다릴 일이 없으므로 중단하지 않고 바로 돌려준다. */
        @Override
        public Object call(@NotNull JsonObject json, @NotNull Continuation<? super McpToolCallResult> continuation) {
            Project project = McpCallInfoKt.getProject(continuation.getContext());
            return McpToolCallResult.Companion.text(
                    answer.apply(project, new Gson().fromJson(json.toString(), Arguments.class)), null);
        }
    }
}
