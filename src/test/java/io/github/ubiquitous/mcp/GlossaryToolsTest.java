package io.github.ubiquitous.mcp;

import com.intellij.mcpserver.McpToolsProvider;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;

import java.util.List;

public class GlossaryToolsTest extends BasePlatformTestCase {

    private static final String GLOSSARY = """
            | 한국어 | 영어 | 설명 |
            |---|---|---|
            | 협력사 | Party | 함께 일하는 외부 회사. 거래처라고 쓰지 않는다 |
            | 수강 | Enrollment | 회원이 강의를 신청하는 것 |
            """;

    public void test도구가_MCP_서버에_등록된다() {
        List<String> names = McpToolsProvider.Companion.getEP().getExtensionList().stream()
                .filter(GlossaryToolsProvider.class::isInstance).flatMap(provider -> provider.getTools().stream())
                .map(tool -> tool.getDescriptor().getName()).toList();
        assertEquals(List.of("find_glossary_terms"), names);
    }

    public void test관련_용어를_찾는다() {
        assertTrue(GlossaryTools.find(getProject(), "거래처").contains("no glossary"));
        StringBuilder large = new StringBuilder(GLOSSARY);
        for (int i = 0; i < 100; i++) large.append("| 항목").append(i).append(" | Thing").append((char) ('A' + i % 26)).append(" | |\n");
        myFixture.addFileToProject("glossary.md", large.toString());
        String found = GlossaryTools.find(getProject(), "거래처를 등록한다");
        assertTrue(found, found.contains("협력사 = Party"));
        assertFalse(found, found.contains("수강"));
        assertTrue(GlossaryTools.find(getProject(), "qqq").contains("No matching term"));
    }
}
