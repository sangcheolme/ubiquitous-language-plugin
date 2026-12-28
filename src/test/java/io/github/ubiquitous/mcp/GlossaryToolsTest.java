package io.github.ubiquitous.mcp;

import com.intellij.mcpserver.McpToolsProvider;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.testFramework.ExtensionTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.source.GlossarySource;
import io.github.ubiquitous.source.SourceSync;
import io.github.ubiquitous.source.TableChange;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class GlossaryToolsTest extends BasePlatformTestCase {

    private static final String GLOSSARY = """
            | 한국어 | 영어 | 설명 |
            |---|---|---|
            | 협력사 | Party | 함께 일하는 외부 회사. 거래처라고 쓰지 않는다 |
            | 수강 | Enrollment | 회원이 강의를 신청하는 것 |
            """;

    public void testToolsAreRegisteredWithTheMcpServer() {
        List<String> names = McpToolsProvider.Companion.getEP().getExtensionList().stream()
                .filter(GlossaryToolsProvider.class::isInstance).flatMap(provider -> provider.getTools().stream())
                .map(tool -> tool.getDescriptor().getName()).toList();
        assertEquals(List.of("find_glossary_terms", "add_glossary_terms", "update_glossary_term"), names);
    }

    public void testFindsRelatedTerms() {
        assertTrue(GlossaryTools.find(getProject(), "거래처").contains("no glossary"));
        StringBuilder large = new StringBuilder(GLOSSARY);
        for (int i = 0; i < 100; i++) large.append("| 항목").append(i).append(" | Thing").append((char) ('A' + i % 26)).append(" | |\n");
        myFixture.addFileToProject("glossary.md", large.toString());
        String found = GlossaryTools.find(getProject(), "거래처를 등록한다");
        assertTrue(found, found.contains("협력사 = Party"));
        assertFalse(found, found.contains("수강"));
        assertTrue(GlossaryTools.find(getProject(), "qqq").contains("No matching term"));
        assertFalse(found, found.contains("Naming rules"));
    }

    public void testReturnsNamingRulesToo() throws IOException {
        GlossaryService service = GlossaryService.getInstance(getProject());
        service.updateRules("", "- DTO는 Response로 끝낸다");
        assertTrue(GlossaryTools.find(getProject(), "회원").contains("- DTO는 Response로 끝낸다"));
        service.add(List.of(new Term("회원", "Member", "")));
        String found = GlossaryTools.find(getProject(), "회원");
        assertTrue(found, found.contains("회원 = Member") && found.contains("- DTO는 Response로 끝낸다"));
    }

    private String run(ThrowableComputable<String, IOException> work) {
        return PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                return work.compute();
            } catch (IOException e) {
                return "ERROR " + e.getMessage();
            }
        }), 20_000);
    }

    private static GlossaryEdits.NewTerm term(String word, String code) {
        return new GlossaryEdits.NewTerm(word, code, "설명\n둘째 줄", "entity", null);
    }

    private String add(GlossaryEdits.Approval approval, GlossaryEdits.NewTerm... terms) {
        return run(() -> GlossaryEdits.add(getProject(), new GlossaryEdits.Addition(List.of(terms)), approval));
    }

    private String update(GlossaryEdits.Approval approval, GlossaryEdits.Update update) {
        return run(() -> GlossaryEdits.update(getProject(), update, approval));
    }

    private List<Term> terms() {
        return GlossaryService.getInstance(getProject()).terms();
    }

    public void testAddsOnlyApprovedTerms() {
        myFixture.addFileToProject("glossary.md", GLOSSARY);
        String declined = add((project, rows) -> List.of(), term("쿠폰", "Coupon"));
        assertTrue(declined, declined.contains("declined"));
        assertEquals(2, terms().size());

        String answer = add((project, rows) -> rows.subList(0, 1), term("쿠폰", "Coupon"), term("후기", "Review"),
                term("협력사", "Vendor"), term("신청", "Enrollment"), term("빈 것", ""));
        assertTrue(answer, answer.startsWith("Saved: 쿠폰 = Coupon\nThe user declined 후기 = Review."));
        assertTrue(answer, answer.contains("unchanged: 협력사 = Party") && answer.contains("unchanged: 수강 = Enrollment")
                && answer.contains("Skipped 빈 것"));
        assertEquals(3, terms().size());
        assertEquals("설명\n둘째 줄", terms().getLast().description());
        // Does not create a column in a glossary without a type column
        assertFalse(GlossaryService.getInstance(getProject()).columns().contains(GlossaryMarkdown.TYPE));
        // Does not ask when all terms already exist
        add((project, rows) -> { throw new AssertionError(); }, term("쿠폰", "Coupon"));
    }

    public void testCreatesAGlossaryAndAdjustsTypes() {
        add((project, rows) -> rows, term("쿠폰", "Coupon"));
        assertEquals("- 쿠폰 = Coupon [엔티티] : 설명 둘째 줄", terms().getFirst().toLine());
        assertTrue(run(() -> GlossaryEdits.add(getProject(), new GlossaryEdits.Addition(null), (project, rows) -> rows))
                .startsWith("ERROR"));
    }

    public void testEditsATerm() {
        myFixture.addFileToProject("glossary.md", GLOSSARY);
        GlossaryEdits.Update rename = new GlossaryEdits.Update("party", null, "Partner", null, null, null);
        assertTrue(update((project, rows) -> List.of(), rename).contains("declined"));
        assertEquals("Party", terms().getFirst().code());
        String answer = update((project, rows) -> rows, rename);
        assertTrue(answer, answer.startsWith("Saved. 협력사 = Party is now 협력사 = Partner.") && answer.contains("ask the user"));
        assertEquals("Partner", terms().getFirst().code());
        assertEquals("협력사", terms().getFirst().word());
        // An empty string clears a value, and a value left out stays
        assertFalse(update((project, rows) -> rows, new GlossaryEdits.Update("수강", null, null, "", null, null)).contains("ask the user"));
        assertEquals(List.of("수강", "Enrollment", ""),
                List.of(terms().getLast().word(), terms().getLast().code(), terms().getLast().description()));
        GlossaryEdits.Approval never = (project, rows) -> { throw new AssertionError(); };
        assertTrue(update(never, new GlossaryEdits.Update("없는 말", "a", null, null, null, null)).startsWith("ERROR No term"));
        assertTrue(update(never, new GlossaryEdits.Update("수강", "협력사", null, null, null, null)).startsWith("ERROR Another term"));
        assertTrue(update(never, new GlossaryEdits.Update("수강", null, " ", null, null, null)).startsWith("ERROR"));
        assertTrue(update(never, new GlossaryEdits.Update("수강", "수강", null, null, null, null)).startsWith("Nothing"));
    }

    public void testSavesToTheSheetWhenItIsTheSource() throws Exception {
        List<List<String>> sheet = new ArrayList<>(List.of(List.of("용어", "코드"), List.of("회원", "Member")));
        boolean[] ready = {true};
        GlossarySource source = new GlossarySource() {
            public String id() { return "memory"; }
            public String name() { return "Memory"; }
            public String url(String location) { return "https://example.com/" + location; }
            public Map<String, String> logins() { return Map.of(); }
            public boolean ready(String location) { return ready[0]; }
            public void signOut(String login) { }
            public void signIn(javax.swing.JComponent parent) { }
            public String connect(Project project, String wanted) { return "a"; }
            public Table read(String location) { return () -> List.copyOf(sheet); }
            public void write(String location, Table before, TableChange change) { sheet.addAll(change.newRows()); }
        };
        ExtensionTestUtil.maskExtensions(GlossarySource.EP, List.of(source), getTestRootDisposable());
        myFixture.addFileToProject("glossary.md", "| 용어 | 코드 |\n|---|---|\n| 회원 | Member |\n");
        SourceSync.connect(getProject(), source);
        // A term someone added to the sheet in the meantime counts as a duplicate too
        sheet.add(List.of("후기", "Review"));
        String answer = add((project, rows) -> rows, new GlossaryEdits.NewTerm("쿠폰", "Coupon", "", null, null), term("후기", "Review"));
        assertTrue(answer, answer.startsWith("Saved: 쿠폰 = Coupon") && answer.contains("unchanged: 후기"));
        assertEquals(List.of("쿠폰", "Coupon"), sheet.getLast());
        assertEquals(3, terms().size());
        ready[0] = false;
        assertTrue(add((project, rows) -> rows, term("강의", "Course")).startsWith("ERROR The glossary is kept in Memory"));
        assertEquals(4, sheet.size());
    }
}
