package io.github.ubiquitous;

import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import io.github.ubiquitous.glossary.AgentGuide;

import java.util.List;

public class AgentGuideTest extends BasePlatformTestCase {

    private List<String> recommended() {
        return AgentGuide.targets(getProject()).stream().filter(AgentGuide.Target::recommended)
                .map(AgentGuide.Target::file).toList();
    }

    public void testCreatesBothFilesWhenMissingAndDoesNotAddTwice() throws Exception {
        assertEquals(List.of("CLAUDE.md", "AGENTS.md"), recommended());
        assertEquals(List.of("CLAUDE.md", "AGENTS.md"), AgentGuide.add(getProject(), recommended()));
        assertEquals(List.of(), recommended());
        assertEquals(List.of(), AgentGuide.add(getProject(), List.of("CLAUDE.md")));
    }

    public void testKeepsExistingContentAndAppends() throws Exception {
        var file = myFixture.addFileToProject("CLAUDE.md", "# 규칙\n- 한국어로 답한다\n\n\n").getVirtualFile();
        assertEquals(List.of("CLAUDE.md"), recommended());
        AgentGuide.add(getProject(), recommended());
        assertEquals("# 규칙\n- 한국어로 답한다\n\n" + AgentGuide.text(), VfsUtilCore.loadText(file));
    }

    public void testAddsOnlyToTheImportedFile() throws Exception {
        myFixture.addFileToProject("CLAUDE.md", "@AGENTS.md\n");
        myFixture.addFileToProject("AGENTS.md", "규칙\n");
        assertEquals(List.of("AGENTS.md"), recommended());
        AgentGuide.add(getProject(), recommended());
        assertTrue(AgentGuide.targets(getProject()).stream().allMatch(AgentGuide.Target::added));
    }
}
