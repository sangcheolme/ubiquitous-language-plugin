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

    public void test파일이_없으면_둘_다_만들고_두_번_넣지_않는다() throws Exception {
        assertEquals(List.of("CLAUDE.md", "AGENTS.md"), recommended());
        assertEquals(List.of("CLAUDE.md", "AGENTS.md"), AgentGuide.add(getProject(), recommended()));
        assertEquals(List.of(), recommended());
        assertEquals(List.of(), AgentGuide.add(getProject(), List.of("CLAUDE.md")));
    }

    public void test기존_내용을_지키고_끝에_더한다() throws Exception {
        var file = myFixture.addFileToProject("CLAUDE.md", "# 규칙\n- 한국어로 답한다\n\n\n").getVirtualFile();
        assertEquals(List.of("CLAUDE.md"), recommended());
        AgentGuide.add(getProject(), recommended());
        assertEquals("# 규칙\n- 한국어로 답한다\n\n" + AgentGuide.text(), VfsUtilCore.loadText(file));
    }

    public void test불러오는_파일이_있으면_그_파일에만_넣는다() throws Exception {
        myFixture.addFileToProject("CLAUDE.md", "@AGENTS.md\n");
        myFixture.addFileToProject("AGENTS.md", "규칙\n");
        assertEquals(List.of("AGENTS.md"), recommended());
        AgentGuide.add(getProject(), recommended());
        assertTrue(AgentGuide.targets(getProject()).stream().allMatch(AgentGuide.Target::added));
    }
}
