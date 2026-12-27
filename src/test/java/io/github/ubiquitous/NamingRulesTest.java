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

    public void test제목_아래의_규칙만_읽는다() {
        assertEquals("", NamingRules.read("# 용어 사전\n\n" + TABLE));
        assertEquals("- a\n- b", NamingRules.read("# 용어 사전\n\n## 이름 규칙\n\n- a\n- b\n\n## 용어\n" + TABLE));
        assertEquals("- a\n### DTO\n- b", NamingRules.read("## Naming Rules ##\n- a\n### DTO\n- b\n# 다음\n- c"));
        // 표가 바로 이어지면 표와 그 제목은 규칙이 아니다
        assertEquals("- a", NamingRules.read("## 이름 규칙\n- a\n### 용어\n\n" + TABLE));
        assertEquals("- a", NamingRules.read("## 이름 규칙\n- a\n\n<!-- ubiquitous-language source=google-sheet location=x hash=1 -->\n> 안내\n\n" + TABLE));
        // 코드 블록 안의 제목은 예시다
        assertEquals("", NamingRules.read("```\n## 이름 규칙\n- a\n```\n" + TABLE));
        assertEquals("- a\n```\n# b\n```", NamingRules.read("## 이름 규칙\n- a\n```\n# b\n```\n## 끝\n"));
    }

    public void test규칙을_적어도_표와_글은_그대로다() {
        assertEquals("# 용어 사전\n소개\n\n## 이름 규칙\n- a\n\n## 용어\n\n" + TABLE, NamingRules.write("# 용어 사전\n소개\n\n" + TABLE, "- a"));
        assertEquals("## 이름 규칙\n- a\n\n## 용어\n\n" + TABLE, NamingRules.write(TABLE, "- a"));
        String grouped = "# 용어 사전\n\n## 회원\n### 가입\n\n" + TABLE + "\n## 결제\n\n" + TABLE;
        assertEquals("# 용어 사전\n\n## 이름 규칙\n- a\n\n" + grouped.substring("# 용어 사전\n\n".length()), NamingRules.write(grouped, "- a"));
        for (String before : List.of("# 용어 사전\n소개\n\n" + TABLE, TABLE, grouped, "", "# 용어 사전\n### 묶음\n" + TABLE, "## 이름 규칙\n- 옛것\n### 용어\n" + TABLE)) {
            String written = NamingRules.write(before, "- a\n- b");
            assertEquals("- a\n- b", NamingRules.read(written));
            assertEquals(words(before), words(written));
            assertEquals("- c", NamingRules.read(NamingRules.write(written, "- c")));
            // 비우면 제목까지 지운다
            String removed = NamingRules.write(written, " ");
            assertFalse(removed, removed.contains("이름 규칙"));
            assertEquals(words(before), words(removed));
        }
        assertEquals(TABLE, NamingRules.write(TABLE, ""));
    }

    private static List<String> words(String markdown) {
        return GlossaryMarkdown.parse(markdown).stream().map(Term::word).toList();
    }

    public void test규칙만_있는_파일에_용어를_더하면_표의_제목을_만든다() {
        String rules = NamingRules.write("# 용어 사전\n", "- a");
        String added = GlossaryMarkdown.append(rules, List.of(new Term("쿠폰", "Coupon", "")));
        assertTrue(added, added.contains("- a\n\n## 용어\n\n| "));
        assertEquals("- a", NamingRules.read(added));
        assertEquals(List.of("쿠폰"), words(added));
    }

    public void test한_줄에_하나씩_고친다() {
        assertEquals("a\nb", NamingRules.toLines("- a\n\n* b"));
        assertEquals("- a\n  - b", NamingRules.toLines("- a\n  - b"));
        assertEquals("- a\n- b\n  c\n1. d\n- # e", NamingRules.toList(" a\n- b\n  c\n1. d\n# e \n"));
    }

    public void test긴_규칙은_줄_단위로_줄여_보낸다() {
        String rules = "- 규칙은 한 줄에 하나씩 적는다\n".repeat(200).strip();
        String sent = new Glossary(List.of(), rules).rules();
        assertTrue(sent.length() <= NamingRules.MAX && sent.length() > NamingRules.MAX - 50);
        assertTrue(sent.endsWith("적는다"));
        assertEquals(NamingRules.MAX, new Glossary(List.of(), "a".repeat(5000)).rules().length());
    }

    public void test파일에_저장하고_그사이_바뀌었으면_덮어쓰지_않는다() throws Exception {
        myFixture.addFileToProject("glossary.md", "# 용어 사전\n\n" + TABLE);
        GlossaryService service = GlossaryService.getInstance(getProject());
        service.updateRules("", "- a");
        assertEquals("- a", service.rules());
        assertEquals("- a", service.glossary().rules());
        assertEquals(1, service.terms().size());
        assertThrows(IOException.class, () -> service.updateRules("", "- b"));
        assertEquals("- a", service.rules());
    }

    public void test구글_시트를_원본으로_써도_규칙을_지킨다() {
        List<List<String>> rows = List.of(List.of("용어", "코드"), List.of("강의", "Course"));
        var source = new io.github.ubiquitous.source.google.GoogleSheetSource();
        for (String before : List.of("# 용어 사전\n\n" + TABLE, "# 용어 사전\n")) {
            String linked = io.github.ubiquitous.source.SourceLink.pull(NamingRules.write(before, "- a"), source, "x/1", rows);
            assertEquals("- a", NamingRules.read(linked));
            // 연결한 뒤에 규칙을 처음 적거나 고쳐도 표를 직접 고친 것으로 보지 않는다
            String late = NamingRules.write(io.github.ubiquitous.source.SourceLink.pull(before, source, "x/1", rows), "- a");
            for (String text : List.of(linked, late, NamingRules.write(linked, "- b\n- c"))) {
                assertFalse(text, io.github.ubiquitous.source.SourceLink.of(text).edited(text));
                String again = io.github.ubiquitous.source.SourceLink.pull(text, source, "x/1", rows);
                assertEquals(text, again);
                assertEquals(List.of("강의"), words(again));
            }
        }
    }

    public void test파일이_없으면_만든다() throws Exception {
        GlossaryService service = GlossaryService.getInstance(getProject());
        service.updateRules("", "- a");
        assertEquals("glossary.md", service.findFile().getName());
        assertEquals("- a", service.glossary().rules());
    }
}
