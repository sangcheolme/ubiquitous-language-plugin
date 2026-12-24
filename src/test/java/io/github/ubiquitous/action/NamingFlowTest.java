package io.github.ubiquitous.action;

import com.intellij.codeInsight.template.impl.TemplateManagerImpl;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase;
import io.github.ubiquitous.ai.AiClient;
import io.github.ubiquitous.ai.Provider;
import io.github.ubiquitous.ai.Suggestion;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.settings.AiSettings;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class NamingFlowTest extends LightJavaCodeInsightFixtureTestCase {

    private static final String GLOSSARY = """
            # 용어 사전

            | 한국어 | 영어 | 설명 |
            |---|---|---|
            | 회원 | Member | 강의를 수강하는 사용자 |
            | 강의 | Course | 교육과정 |
            | 수강 | Enrollment | 회원이 강의를 학습하는 것 |
            """;
    private static final List<Term> TERMS = io.github.ubiquitous.glossary.GlossaryMarkdown.parse(GLOSSARY);
    private static final String ANSWER =
            "{\"names\":[{\"name\":\"enroll\",\"reason\":\"r\",\"terms\":[\"수강\"]}],\"newTerms\":[]}";

    private NamingTarget target(String intent) {
        return NamingTarget.of(getProject(), myFixture.getEditor(), myFixture.getFile(),
                NamingTarget.findElement(myFixture.getEditor()), intent);
    }

    public void test메서드와_사용처를_함께_바꾼다() {
        myFixture.configureByText("A.java", "class A { void do<caret>It() {} void b() { doIt(); } }");
        NamingTarget target = target("");
        assertEquals("doIt", target.request().currentName());
        assertEquals("method", target.request().kind());
        assertFalse(target.accepts("enroll()"));
        assertFalse(target.accepts("class"));
        assertTrue(target.accepts("enroll"));
        assertTrue(target.apply("enroll"));
        myFixture.checkResult("class A { void enroll() {} void b() { enroll(); } }");
    }

    public void test사용처에서_실행해도_선언을_바꾼다() {
        myFixture.configureByText("A.java", "class A { void doIt() {} void b() { do<caret>It(); } }");
        assertTrue(target("").apply("enroll"));
        myFixture.checkResult("class A { void enroll() {} void b() { enroll(); } }");
    }

    public void test선택한_설명을_이름으로_바꾼다() {
        myFixture.configureByText("A.java", "class A { void <selection>회원이 강의를 신청</selection>() {} }");
        assertNull(NamingTarget.findElement(myFixture.getEditor()));
        assertTrue(target("회원이 강의를 신청").apply("enroll"));
        myFixture.checkResult("class A { void enroll() {} }");
    }

    public void test사전을_찾아_읽고_추가한다() throws Exception {
        var file = myFixture.addFileToProject("docs/용어사전.md", GLOSSARY).getVirtualFile();
        GlossaryService service = GlossaryService.getInstance(getProject());
        assertEquals(3, service.terms().size());
        service.add(List.of(new Term("쿠폰", "Coupon", "할인권")));
        assertEquals("Coupon", service.terms().getLast().english());
        assertTrue(VfsUtilCore.loadText(file).contains("| 쿠폰 | Coupon | 할인권 |"));
    }

    public void test사전이_없으면_새로_만든다() throws Exception {
        GlossaryService service = GlossaryService.getInstance(getProject());
        assertNull(service.findFile());
        service.add(List.of(new Term("쿠폰", "Coupon", "할인권")));
        assertEquals("용어사전.md", service.findFile().getName());
        assertEquals(1, service.terms().size());
    }

    public void testClaude_응답을_읽는다() throws Exception {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        settings.provider = Provider.CLAUDE;
        settings.claudePath = script("""
                read -r line
                case "$line" in *'회원 = Member'*) ;; *) exit 3;; esac
                echo '{"type":"system"}'
                case "$*" in
                  *newTerms*) echo '{"type":"result","structured_output":%s}';;
                  *) echo '{"type":"result","structured_output":{"names":["enroll","enroll"," "]}}';;
                esac
                """.formatted(ANSWER));
        AiClient.Names names = names();
        assertFalse(names.detailed());
        assertEquals(1, names.suggestion().names().size());
        assertEquals(List.of("수강"), details(names).names().getFirst().terms());
        settings.claudePath = script("read -r line; echo '{\"type\":\"result\",\"is_error\":true,\"result\":\"Please run /login\"}'");
        assertError("Please run /login");
        settings.claudePath = script("echo boom >&2; exit 2");
        assertError("boom");
    }

    public void testCodex_응답을_읽는다() throws Exception {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        settings.provider = Provider.CODEX;
        settings.codexPath = script("""
                grep -q '회원 = Member' || exit 3
                while [ $# -gt 0 ]; do
                  [ "$1" = "--output-schema" ] && { [ -s "$2" ] || exit 4; }
                  [ "$1" = "--output-last-message" ] && out="$2"
                  shift
                done
                echo '%s' > "$out"
                """.formatted(ANSWER));
        AiClient.Names names = names();
        assertTrue(names.detailed());
        assertEquals("enroll", names.suggestion().names().getFirst().name());
    }

    public void test끝난_대기_프로세스는_새로_켜서_다시_시도한다() throws Exception {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        settings.provider = Provider.CLAUDE;
        Path used = Files.createTempFile("standby", ".txt");
        Files.delete(used);
        // 처음 켠 프로세스는 입력을 받자마자 답 없이 끝난다
        settings.claudePath = script("""
                if mkdir '%s' 2>/dev/null; then read -r line; exit 0; fi
                read -r line
                echo '{"type":"result","structured_output":{"names":["enroll"]}}'
                """.formatted(used));
        AiClient.warmUp();
        for (int i = 0; i < 50 && !Files.exists(used); i++) Thread.sleep(100);
        assertTrue(Files.exists(used));
        assertEquals("enroll", names().suggestion().names().getFirst().name());
    }

    public void test받은_추천과_사전_후보가_Rename_목록에_나온다() {
        myFixture.addFileToProject("용어사전.md", """
                | 한국어 | 영어 | 비권장 |
                |---|---|---|
                | 협력사 | Party | 거래처, Customer |
                """);
        myFixture.configureByText("A.java", "class A { Object find<caret>Customer() { return null; } String customer; }");
        NamingTarget target = target("");
        target.remember(List.of("loadParty", "findCustomer"));
        var method = myFixture.getFile() instanceof com.intellij.psi.PsiJavaFile file ? file.getClasses()[0].getMethods()[0] : null;
        var names = new java.util.LinkedHashSet<String>();
        com.intellij.refactoring.rename.NameSuggestionProvider.suggestNames(method, method, names);
        // IDE의 제안을 먼저 두고 그 아래에 더한다
        assertEquals(List.of("customer", "loadParty", "findParty"), List.copyOf(names));

        var fieldNames = new java.util.LinkedHashSet<String>();
        var field = method.getContainingClass().getFields()[0];
        com.intellij.refactoring.rename.NameSuggestionProvider.suggestNames(field, field, fieldNames);
        assertEquals("party", fieldNames.getLast());
    }

    public void test인라인_Rename을_열면_후보가_목록에_뜬다() {
        TemplateManagerImpl.setTemplateTesting(getTestRootDisposable());
        myFixture.addFileToProject("용어사전.md", """
                | 한국어 | 영어 | 비권장 |
                |---|---|---|
                | 협력사 | Party | Customer |
                """);
        myFixture.configureByText("A.java", "class A { Object find<caret>Customer() { return null; } }");
        target("").remember(List.of("loadParty"));
        myFixture.performEditorAction("RenameElement");
        var shown = myFixture.getLookupElementStrings();
        assertEquals(List.of("loadParty", "findParty"), shown.subList(shown.size() - 2, shown.size()));
    }

    public void test필드도_사용처까지_바꾼다() {
        myFixture.configureByText("A.java", "class A { int da<caret>ta; int b() { return data; } }");
        assertEquals("field", target("").request().kind());
        assertTrue(target("").apply("price"));
        myFixture.checkResult("class A { int price; int b() { return price; } }");
    }

    /** LIVE_AI=1 일 때만 로그인된 Claude 계정을 실제로 호출한다. */
    public void test실제_Claude_계정으로_추천받는다() throws Exception {
        if (!"1".equals(System.getenv("LIVE_AI"))) return;
        AiSettings.Data settings = AiSettings.getInstance().getState();
        settings.provider = Provider.CLAUDE;
        settings.claudePath = "";
        AiClient.warmUp();
        Thread.sleep(2500);
        long start = System.nanoTime();
        AiClient.Names known = names();
        long fast = (System.nanoTime() - start) / 1_000_000;
        myFixture.configureByText("B.java", """
                class CourseService {
                    // 강의 결제 금액에 할인 쿠폰을 적용한다
                    int pro<caret>cess(int price, long couponId) { return price - find(couponId); }
                    int find(long id) { return 0; }
                }""");
        NamingTarget target = target("");
        AiClient.Names coupon = namesFor(target);
        start = System.nanoTime();
        Suggestion missing = detailsFor(target, coupon);
        long detail = (System.nanoTime() - start) / 1_000_000;
        Files.writeString(Path.of(System.getProperty("java.io.tmpdir"), "live-ai.txt"),
                "names " + fast + "ms " + known + "\ndetails " + detail + "ms " + missing);
        assertTrue(known.suggestion().names().stream().anyMatch(name -> name.name().toLowerCase().contains("enroll")));
        assertEquals(coupon.suggestion().names().stream().map(Suggestion.Name::name).toList(),
                missing.names().stream().map(Suggestion.Name::name).toList());
        assertFalse(missing.newTerms().isEmpty());
    }

    private AiClient.Names names() throws Exception {
        myFixture.configureByText("A.java", """
                class Student {
                    // 회원이 강의를 신청한다
                    void do<caret>It(Course course) {}
                }""");
        return namesFor(target(""));
    }

    private static AiClient.Names namesFor(NamingTarget target) throws Exception {
        return background(() -> AiClient.names(target.request(), TERMS, new EmptyProgressIndicator()));
    }

    private Suggestion details(AiClient.Names names) throws Exception {
        return detailsFor(target(""), names);
    }

    private static Suggestion detailsFor(NamingTarget target, AiClient.Names names) throws Exception {
        return background(() -> AiClient.details(target.request(), names.suggestion().names(), TERMS,
                new EmptyProgressIndicator()));
    }

    private static <T> T background(java.util.concurrent.Callable<T> task) throws Exception {
        return com.intellij.util.concurrency.AppExecutorUtil.getAppExecutorService().submit(task).get();
    }

    private void assertError(String message) throws Exception {
        try {
            names();
        } catch (java.util.concurrent.ExecutionException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(message));
            return;
        }
        fail("오류가 나야 한다");
    }

    private String script(String body) throws Exception {
        Path script = Files.createTempFile("fake-ai", ".sh");
        Files.writeString(script, "#!/bin/sh\n[ -n \"$ANTHROPIC_API_KEY$CODEX_API_KEY\" ] && exit 9\n" + body);
        assertTrue(script.toFile().setExecutable(true));
        script.toFile().deleteOnExit();
        return script.toString();
    }

    @Override
    protected void tearDown() throws Exception {
        AiSettings.getInstance().loadState(new AiSettings.Data());
        super.tearDown();
    }
}
