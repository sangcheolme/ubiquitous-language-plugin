package io.github.ubiquitous;

import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import io.github.ubiquitous.glossary.Glossary;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.NamingRules;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.settings.AiSettings;

import java.io.IOException;
import java.util.List;

public class NamingRulesTest extends BasePlatformTestCase {

    private static final String TABLE = "| 용어 | 코드 |\n|---|---|\n| 회원 | Member |\n";
    private String language;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        language = AiSettings.getInstance().getState().language;
        AiSettings.getInstance().getState().language = "ko";
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            AiSettings.getInstance().getState().language = language;
        } finally {
            super.tearDown();
        }
    }

    public void testReadsOnlyRulesUnderTheHeading() {
        assertEquals("", NamingRules.read("# 용어 사전\n\n" + TABLE));
        assertEquals("- a\n- b", NamingRules.read("# 용어 사전\n\n## 이름 규칙\n\n- a\n- b\n\n## 용어\n" + TABLE));
        assertEquals("- a\n### DTO\n- b", NamingRules.read("## Naming Rules ##\n- a\n### DTO\n- b\n# 다음\n- c"));
        // If the table follows directly, the table and its heading are not rules
        assertEquals("- a", NamingRules.read("## 이름 규칙\n- a\n### 용어\n\n" + TABLE));
        assertEquals("- a", NamingRules.read("## 이름 규칙\n- a\n\n<!-- ubiquitous-language source=google-sheet location=x hash=1 -->\n> 안내\n\n" + TABLE));
        // A heading inside a code block is an example
        assertEquals("", NamingRules.read("```\n## 이름 규칙\n- a\n```\n" + TABLE));
        assertEquals("- a\n```\n# b\n```", NamingRules.read("## 이름 규칙\n- a\n```\n# b\n```\n## 끝\n"));
    }

    public void testWritingRulesKeepsTablesAndText() {
        assertEquals("# 용어 사전\n소개\n\n## 이름 규칙\n- a\n\n## 용어\n\n" + TABLE, NamingRules.write("# 용어 사전\n소개\n\n" + TABLE, "- a"));
        assertEquals("## 이름 규칙\n- a\n\n## 용어\n\n" + TABLE, NamingRules.write(TABLE, "- a"));
        String grouped = "# 용어 사전\n\n## 회원\n### 가입\n\n" + TABLE + "\n## 결제\n\n" + TABLE;
        assertEquals("# 용어 사전\n\n## 이름 규칙\n- a\n\n" + grouped.substring("# 용어 사전\n\n".length()), NamingRules.write(grouped, "- a"));
        for (String before : List.of("# 용어 사전\n소개\n\n" + TABLE, TABLE, grouped, "", "# 용어 사전\n### 묶음\n" + TABLE,
                "## 이름 규칙\n- 옛것\n### 용어\n" + TABLE)) {
            String written = NamingRules.write(before, "- a\n- b");
            assertEquals("- a\n- b", NamingRules.read(written));
            assertEquals(words(before), words(written));
            assertEquals("- c", NamingRules.read(NamingRules.write(written, "- c")));
            // Empty rules remove the heading too
            String removed = NamingRules.write(written, " ");
            assertFalse(removed, removed.contains("이름 규칙"));
            assertEquals(words(before), words(removed));
        }
        assertEquals(TABLE, NamingRules.write(TABLE, ""));
    }

    private static List<String> words(String markdown) {
        return GlossaryMarkdown.parse(markdown).stream().map(Term::word).toList();
    }

    public void testAddingTermsToAFileWithOnlyRulesCreatesATableHeading() {
        String rules = NamingRules.write("# 용어 사전\n", "- a");
        String added = GlossaryMarkdown.append(rules, List.of(new Term("쿠폰", "Coupon", "")));
        assertTrue(added, added.contains("- a\n\n## 용어\n\n| "));
        assertEquals("- a", NamingRules.read(added));
        assertEquals(List.of("쿠폰"), words(added));
    }

    public void testEditsRulesOnePerLine() {
        assertEquals("a\nb", NamingRules.toLines("- a\n\n* b"));
        assertEquals("- a\n  - b", NamingRules.toLines("- a\n  - b"));
        assertEquals("- a\n- b\n  c\n1. d\n- # e", NamingRules.toList(" a\n- b\n  c\n1. d\n# e \n"));
    }

    public void testCutsLongRulesAtLineBreaks() {
        String rules = "- 규칙은 한 줄에 하나씩 적는다\n".repeat(200).strip();
        String sent = new Glossary(List.of(), rules).rules();
        assertTrue(sent.length() <= NamingRules.MAX && sent.length() > NamingRules.MAX - 50);
        assertTrue(sent.endsWith("적는다"));
        assertEquals(NamingRules.MAX, new Glossary(List.of(), "a".repeat(5000)).rules().length());
    }

    public void testSavesToTheFileButNotOverAConcurrentChange() throws Exception {
        myFixture.addFileToProject("glossary.md", "# 용어 사전\n\n" + TABLE);
        GlossaryService service = GlossaryService.getInstance(getProject());
        service.updateRules("", "- a");
        assertEquals("- a", service.rules());
        assertEquals("- a", service.glossary().rules());
        assertEquals(1, service.terms().size());
        assertThrows(IOException.class, () -> service.updateRules("", "- b"));
        assertEquals("- a", service.rules());
    }

    public void testKeepsRulesWithAGoogleSheetAsTheSource() {
        List<List<String>> rows = List.of(List.of("용어", "코드"), List.of("강의", "Course"));
        var source = new io.github.ubiquitous.source.google.GoogleSheetSource();
        for (String before : List.of("# 용어 사전\n\n" + TABLE, "# 용어 사전\n")) {
            String linked = io.github.ubiquitous.source.SourceLink.pull(NamingRules.write(before, "- a"), source, "x/1", rows);
            assertEquals("- a", NamingRules.read(linked));
            // Writing or editing rules after linking does not count as editing the table directly
            String late = NamingRules.write(io.github.ubiquitous.source.SourceLink.pull(before, source, "x/1", rows), "- a");
            for (String text : List.of(linked, late, NamingRules.write(linked, "- b\n- c"))) {
                assertFalse(text, io.github.ubiquitous.source.SourceLink.of(text).edited(text));
                String again = io.github.ubiquitous.source.SourceLink.pull(text, source, "x/1", rows);
                assertEquals(text, again);
                assertEquals(List.of("강의"), words(again));
            }
        }
    }

    public void testCreatesAMissingFile() throws Exception {
        GlossaryService service = GlossaryService.getInstance(getProject());
        service.updateRules("", "- a");
        assertEquals("glossary.md", service.findFile().getName());
        assertEquals("- a", service.glossary().rules());
    }
}
