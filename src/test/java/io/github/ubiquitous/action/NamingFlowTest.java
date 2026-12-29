package io.github.ubiquitous.action;

import com.intellij.codeInsight.lookup.impl.LookupImpl;
import com.intellij.codeInsight.template.impl.TemplateManagerImpl;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase;
import io.github.ubiquitous.ai.NamingRequest;
import io.github.ubiquitous.ai.AiClient;
import io.github.ubiquitous.ai.Provider;
import io.github.ubiquitous.ai.Suggestion;
import io.github.ubiquitous.ai.UsageLog;
import io.github.ubiquitous.glossary.Glossary;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.settings.AiSettings;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class NamingFlowTest extends LightJavaCodeInsightFixtureTestCase {

    private static final UsageLog.Meter METER = new UsageLog.Meter(UsageLog.Feature.NAMES);

    private static final String GLOSSARY = """
            # 용어 사전

            | 한국어 | 영어 | 설명 |
            |---|---|---|
            | 회원 | Member | 강의를 수강하는 사용자 |
            | 강의 | Course | 교육과정 |
            | 수강 | Enrollment | 회원이 강의를 학습하는 것 |
            """;
    private static final Glossary GLOSSARY_TERMS = new Glossary(io.github.ubiquitous.glossary.GlossaryMarkdown.parse(GLOSSARY), "- 규칙");
    private static final String ANSWER =
            "{\"names\":[{\"name\":\"enroll\",\"reason\":\"r\",\"terms\":[\"수강\"]}],\"newTerms\":[]}";

    private NamingTarget target(String intent) {
        return NamingTarget.of(getProject(), myFixture.getEditor(), myFixture.getFile(),
                NamingTarget.findElement(myFixture.getEditor()), intent);
    }

    public void testRenamesAMethodAndItsUsages() {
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

    public void testRenamesTheDeclarationFromAUsage() {
        myFixture.configureByText("A.java", "class A { void doIt() {} void b() { do<caret>It(); } }");
        assertTrue(target("").apply("enroll"));
        myFixture.checkResult("class A { void enroll() {} void b() { enroll(); } }");
    }

    public void testReplacesASelectedDescriptionWithAName() {
        myFixture.configureByText("A.java", "class A { void <selection>회원이 강의를 신청</selection>() {} }");
        assertNull(NamingTarget.findElement(myFixture.getEditor()));
        assertTrue(target("회원이 강의를 신청").apply("enroll"));
        myFixture.checkResult("class A { void enroll() {} }");
    }

    public void testReplacesAnUnresolvedWordAtTheCaret() {
        myFixture.configureByText("report.txt", "def ma<caret>ke(reservations):");
        NamingTarget.selectWord(myFixture.getEditor(), myFixture.getFile());
        assertEquals("make", myFixture.getEditor().getSelectionModel().getSelectedText());
        assertTrue(target("make").apply("countNoShows"));
        myFixture.checkResult("def countNoShows(reservations):");

        myFixture.configureByText("A.java", "class A { void b() { can<caret>c(1); } }");
        assertNull(NamingTarget.findElement(myFixture.getEditor()));
        NamingTarget.selectWord(myFixture.getEditor(), myFixture.getFile());
        assertEquals("canc", myFixture.getEditor().getSelectionModel().getSelectedText());
    }

    public void testDoesNotSelectKeywordsCommentsOrEmptySpots() {
        for (String text : List.of("class A { int b() { ret<caret>urn 1; } }", "class A { // 예<caret>약을 취소한다\n }",
                "class A { String a = \"he<caret>llo\"; }", "class A { <caret> }")) {
            myFixture.configureByText("A.java", text);
            NamingTarget.selectWord(myFixture.getEditor(), myFixture.getFile());
            assertFalse(text, myFixture.getEditor().getSelectionModel().hasSelection());
        }
    }

    public void testFindsReadsAndAddsToTheGlossary() throws Exception {
        var file = myFixture.addFileToProject("docs/glossary.md", GLOSSARY).getVirtualFile();
        GlossaryService service = GlossaryService.getInstance(getProject());
        assertEquals(3, service.terms().size());
        service.add(List.of(new Term("쿠폰", "Coupon", "할인권")));
        assertEquals("Coupon", service.terms().getLast().code());
        assertTrue(VfsUtilCore.loadText(file).contains("| 쿠폰 | Coupon | 할인권 |"));
    }

    public void testEditsAndDeletesTermsAndAddsColumns() throws Exception {
        myFixture.addFileToProject("glossary.md", GLOSSARY);
        GlossaryService service = GlossaryService.getInstance(getProject());
        service.addColumn("담당 팀");
        Term old = service.terms().getFirst();
        service.update(old, "담당 팀", "회원팀");
        assertEquals("회원팀", service.terms().getFirst().get("담당 팀"));
        assertEquals(List.of("한국어", "영어", "설명", "담당 팀"), service.columns().stream().map(service::title).toList());
        // If the window shows something other than the file, no wrong row is edited
        assertThrows(java.io.IOException.class, () -> service.delete(List.of(old)));
        service.delete(service.terms().subList(0, 2));
        assertEquals(List.of("수강"), service.terms().stream().map(Term::word).toList());
    }

    public void testCreatesAGlossaryWhenThereIsNone() throws Exception {
        GlossaryService service = GlossaryService.getInstance(getProject());
        assertNull(service.findFile());
        service.add(List.of(new Term("쿠폰", "Coupon", "할인권")));
        assertEquals("glossary.md", service.findFile().getName());
        assertEquals(1, service.terms().size());
    }

    public void testUsesTheConfiguredPathAndCreatesItsFolders() throws Exception {
        GlossaryService service = GlossaryService.getInstance(getProject());
        myFixture.addFileToProject("용어집.md", GLOSSARY);
        assertNull(service.findFile());
        var settings = io.github.ubiquitous.settings.GlossarySettings.getInstance(getProject()).getState();
        try {
            settings.path = "용어집.md";
            assertEquals(3, service.terms().size());
            settings.path = "./team/domain/terms.md";
            assertEquals("team/domain/terms.md", service.path());
            assertEquals(0, service.terms().size());
            service.add(List.of(new Term("쿠폰", "Coupon", "할인권")));
            assertTrue(service.findFile().getPath(), service.findFile().getPath().endsWith("/team/domain/terms.md"));
            assertEquals(1, service.terms().size());
            settings.path = "team";
            assertThrows(java.io.IOException.class, () -> service.add(List.of(new Term("쿠폰", "Coupon", ""))));
        } finally {
            settings.path = "";
        }
    }

    public void testReadsAClaudeResponse() throws Exception {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        settings.provider = Provider.CLAUDE;
        settings.claudePath = script("""
                read -r line
                case "$line" in *'회원 = Member'*'<naming-rules>'*'- 규칙'*) ;; *) exit 3;; esac
                echo '{"type":"system"}'
                case "$line" in *'Recommended names'*) echo '%1$s'; exit;; esac
                echo '{"type":"result","structured_output":{"names":["enroll","enroll"," "]}}'
                read -r line || exit
                case "$line" in *'회원 = Member'*) exit 4;; *'Recommended names: enroll'*) ;; *) exit 5;; esac
                echo '%1$s'
                """.formatted("{\"type\":\"result\",\"structured_output\":" + ANSWER.replace("\"names\"", "\"reasons\"") + "}"));
        AiClient.Names names = names();
        assertFalse(names.detailed());
        assertEquals(1, names.suggestion().names().size());
        assertEquals(List.of("수강"), details(names).names().getFirst().terms());
        // If the conversation has ended, asks again with the glossary and the code
        assertEquals(List.of("수강"), details(names).names().getFirst().terms());
        settings.claudePath = script("read -r line; echo '{\"type\":\"result\",\"is_error\":true,\"result\":\"Please run /login\"}'");
        assertError("Please run /login");
        settings.claudePath = script("echo boom >&2; exit 2");
        assertError("boom");
    }

    public void testReadsACodexResponse() throws Exception {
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

    public void testRetriesWithANewProcessWhenTheWaitingOneHasEnded() throws Exception {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        settings.provider = Provider.CLAUDE;
        Path used = Files.createTempFile("standby", ".txt");
        Files.delete(used);
        // The first process ends without an answer as soon as it gets input
        settings.claudePath = script("""
                if mkdir '%s' 2>/dev/null; then read -r line; exit 0; fi
                read -r line
                echo '{"type":"result","structured_output":{"names":["enroll"]}}'
                """.formatted(used));
        AiClient.warmUp();
        assertFalse("must not start before consent", Files.exists(used));
        settings.agree();
        settings.standby = false;
        AiClient.warmUp();
        assertFalse(Files.exists(used));
        settings.standby = true;
        AiClient.warmUp();
        for (int i = 0; i < 50 && !Files.exists(used); i++) Thread.sleep(100);
        assertTrue(Files.exists(used));
        assertEquals("enroll", names().suggestion().names().getFirst().name());
    }

    public void testRenameListShowsReceivedSuggestionsAndGlossaryNames() {
        myFixture.addFileToProject("glossary.md", """
                | 용어 | 코드 |
                |---|---|
                | Customer | Party |
                """);
        myFixture.configureByText("A.java", "class A { Object find<caret>Customer() { return null; } String customer; }");
        NamingTarget target = target("");
        target.remember(List.of("loadParty", "findCustomer"));
        var method = myFixture.getFile() instanceof com.intellij.psi.PsiJavaFile file ? file.getClasses()[0].getMethods()[0] : null;
        var names = new java.util.LinkedHashSet<String>();
        com.intellij.refactoring.rename.NameSuggestionProvider.suggestNames(method, method, names);
        // Keeps the IDE's suggestions first and adds ours below
        assertEquals(List.of("customer", "loadParty", "findParty"), List.copyOf(names));

        var fieldNames = new java.util.LinkedHashSet<String>();
        var field = method.getContainingClass().getFields()[0];
        com.intellij.refactoring.rename.NameSuggestionProvider.suggestNames(field, field, fieldNames);
        assertEquals("party", fieldNames.getLast());
    }

    public void testInlineRenameShowsCandidatesInTheList() {
        TemplateManagerImpl.setTemplateTesting(getTestRootDisposable());
        myFixture.addFileToProject("glossary.md", """
                | 용어 | 코드 |
                |---|---|
                | Customer | Party |
                """);
        myFixture.configureByText("A.java", "class A { Object find<caret>Customer() { return null; } }");
        target("").remember(List.of("loadParty"));
        myFixture.performEditorAction("RenameElement");
        var shown = myFixture.getLookupElementStrings();
        assertEquals(List.of("loadParty", "findParty"), shown.subList(shown.size() - 2, shown.size()));
    }

    public void testMarksOnlyOurNamesInTheRenameList() throws Exception {
        TemplateManagerImpl.setTemplateTesting(getTestRootDisposable());
        myFixture.addFileToProject("glossary.md", """
                | 용어 | 코드 |
                |---|---|
                | Customer | Party |
                """);
        myFixture.configureByText("A.java",
                "class A { Object find<caret>Customer() { return customer; } String customer; Object b() { return findCustomer(); } }");
        target("").remember(List.of("loadParty"));
        myFixture.performEditorAction("RenameElement");
        LookupImpl lookup = (LookupImpl) myFixture.getLookup();
        List<String> marks = lookup.getItems().stream().map(item -> {
            var shown = com.intellij.codeInsight.lookup.LookupElementPresentation.renderElement(item);
            assertEquals(shown.getTypeText() != null, shown.getIcon() != null);
            return shown.getItemText() + ":" + shown.getTypeText();
        }).toList();
        assertEquals(List.of("customer:null", "loadParty:AI 추천", "findParty:용어 사전"), marks);
        // Choosing a marked item renames usages too
        lookup.setCurrentItem(lookup.getItems().getLast());
        lookup.finishLookup('\n');
        waitUntil(() -> TemplateManagerImpl.getTemplateState(myFixture.getEditor()) == null);
        myFixture.checkResult("class A { Object findParty() { return customer; } String customer; Object b() { return findParty(); } }");
    }

    public void testAiSuggestionsArriveLateInTheRenameListAndRename() throws Exception {
        LookupImpl lookup = renameWithAi(true);
        assertTrue(lookup.isCalculating());
        waitUntil(() -> !lookup.isCalculating());
        List<String> shown = myFixture.getLookupElementStrings();
        assertEquals("enroll", shown.getLast());
        lookup.setCurrentItem(lookup.getItems().getLast());
        lookup.finishLookup('\n');
        waitUntil(() -> TemplateManagerImpl.getTemplateState(myFixture.getEditor()) == null);
        myFixture.checkResult("class A { void enroll() {} void b() { enroll(); } }");
    }

    public void testRenameDoesNotCallTheAiUntilTurnedOnAndAsksOnce() throws Exception {
        List<com.intellij.notification.Notification> asked = new java.util.ArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(com.intellij.notification.Notifications.TOPIC,
                new com.intellij.notification.Notifications() {
                    @Override
                    public void notify(com.intellij.notification.Notification notification) {
                        asked.add(notification);
                    }
                });
        LookupImpl lookup = renameWithAi(false);
        assertFalse(lookup.isCalculating());
        assertFalse(myFixture.getLookupElementStrings().contains("enroll"));
        assertEquals(1, asked.size());
        assertFalse(AiSettings.getInstance().getState().renameAi);
        lookup.hideLookup(true);
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).gotoEnd(true);
        myFixture.performEditorAction("RenameElement");
        assertEquals(1, asked.size());
        ((com.intellij.notification.NotificationAction) asked.getFirst().getActions().getFirst())
                .actionPerformed(com.intellij.testFramework.TestActionEvent.createTestEvent(), asked.getFirst());
        AiSettings.Data settings = AiSettings.getInstance().getState();
        assertTrue(settings.renameAi && settings.agreed());
        // Switching to another AI asks again whether code may be sent there
        settings.provider = Provider.CODEX;
        assertFalse(settings.agreed());
    }

    public void testAsksBeforeSendingCodeForTheFirstTime() {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        List<String> asked = new java.util.ArrayList<>();
        int[] answer = {com.intellij.openapi.ui.Messages.NO};
        com.intellij.openapi.ui.TestDialogManager.setTestDialog(message -> {
            asked.add(message);
            return answer[0];
        });
        try {
            assertFalse(SuggestNamesAction.agreed(getProject()));
            answer[0] = com.intellij.openapi.ui.Messages.YES;
            assertTrue(SuggestNamesAction.agreed(getProject()));
            assertTrue(SuggestNamesAction.agreed(getProject()));
            assertEquals(2, asked.size());
            assertTrue(asked.getFirst(), asked.getFirst().contains("Claude Code") && asked.getFirst().contains("2,000자"));
            settings.provider = Provider.CODEX;
            assertTrue(SuggestNamesAction.agreed(getProject()));
            assertEquals(3, asked.size());
        } finally {
            com.intellij.openapi.ui.TestDialogManager.setTestDialog(com.intellij.openapi.ui.TestDialog.DEFAULT);
        }
    }

    public void testConsentRemainsAfterReloadingSettings() {
        AiSettings.Data data = new AiSettings.Data();
        data.provider = Provider.CODEX;
        data.agree();
        AiSettings.Data copy = com.intellij.util.xmlb.XmlSerializer.deserialize(com.intellij.util.xmlb.XmlSerializer.serialize(data),
                AiSettings.Data.class);
        assertTrue(copy.agreed());
        // Someone who turned on Rename before 0.20 is not asked again
        AiSettings.Data old = new AiSettings.Data();
        old.renameAi = true;
        AiSettings.getInstance().loadState(old);
        assertTrue(AiSettings.getInstance().getState().agreed());
    }

    public void testAiSuggestionsAppearForClassRename() throws Exception {
        assertRenameRecommends("class Mail<caret>Sender { MailSender next; }", "class enroll { enroll next; }");
    }

    public void testAiSuggestionsAppearForFieldRename() throws Exception {
        assertRenameRecommends("class A { String ti<caret>tle; String b() { return title; } }",
                "class A { String enroll; String b() { return enroll; } }");
    }

    public void testAiSuggestionsAppearForParameterRename() throws Exception {
        assertRenameRecommends("class A { String b(String ti<caret>tle) { return title; } }",
                "class A { String b(String enroll) { return enroll; } }");
    }

    public void testAiSuggestionsAppearForLocalVariableUsageRename() throws Exception {
        assertRenameRecommends("class A { String b() { String title = null; return ti<caret>tle; } }",
                "class A { String b() { String enroll = null; return enroll; } }");
    }

    private List<com.intellij.notification.Notification> notifications() {
        List<com.intellij.notification.Notification> shown = new java.util.ArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(com.intellij.notification.Notifications.TOPIC,
                new com.intellij.notification.Notifications() {
                    @Override
                    public void notify(com.intellij.notification.Notification notification) {
                        shown.add(notification);
                    }
                });
        return shown;
    }

    private void press(com.intellij.notification.Notification notification) {
        ((com.intellij.notification.NotificationAction) notification.getActions().getFirst())
                .actionPerformed(com.intellij.testFramework.TestActionEvent.createTestEvent(), notification);
    }

    private void choose(LookupImpl lookup, String name) {
        waitUntil(() -> !lookup.isCalculating());
        lookup.setCurrentItem(lookup.getItems().stream().filter(item -> item.getLookupString().equals(name)).findFirst().orElseThrow());
        untilRenamed(() -> lookup.finishLookup('\n'));
    }

    /** The text changes while the user picks a name, but the rename itself ends a little later. */
    private void untilRenamed(Runnable action) {
        boolean[] done = {false};
        var connection = getProject().getMessageBus().connect(getTestRootDisposable());
        connection.subscribe(com.intellij.refactoring.listeners.RefactoringEventListener.REFACTORING_EVENT_TOPIC,
                new com.intellij.refactoring.listeners.RefactoringEventListener() {
                    @Override
                    public void refactoringDone(String id, com.intellij.refactoring.listeners.RefactoringEventData data) {
                        done[0] = true;
                    }
                });
        action.run();
        waitUntil(() -> done[0]);
        connection.disconnect();
        com.intellij.testFramework.PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    }

    /** Claude answers with names, and with a term once it is asked about the chosen name. Each request adds a line. */
    private Path claudeWithTerms() throws Exception {
        Path asked = Files.createTempFile("asked", "");
        AiSettings.getInstance().getState().claudePath = script("""
                read -r line
                case "$line" in *'Chosen name'*'Coupon'*) echo terms >> %1$s
                  echo '{"type":"result","structured_output":{"newTerms":[{"type":"","word":"쿠폰","code":"Coupon","description":"할인권","reason":""},{"type":"","word":"환불","code":"Refund","description":"","reason":""}]}}'; exit;; esac
                echo names >> %1$s
                echo '{"type":"result","structured_output":{"names":["applyCoupon","enrollMember"]}}'
                """.formatted(asked));
        return asked;
    }

    private LookupImpl openRename(String code) {
        TemplateManagerImpl.setTemplateTesting(getTestRootDisposable());
        AiSettings.Data settings = AiSettings.getInstance().getState();
        settings.renameAi = true;
        settings.agree();
        myFixture.configureByText("A.java", code);
        myFixture.performEditorAction("RenameElement");
        return (LookupImpl) myFixture.getLookup();
    }

    public void testRenameReportsUnknownWordsAndAsksTheAiOnlyWhenPressed() throws Exception {
        myFixture.addFileToProject("glossary.md", GLOSSARY);
        AiSettings.getInstance().getState().provider = Provider.CLAUDE;
        Path asked = claudeWithTerms();
        var shown = notifications();
        choose(openRename("class A { void pro<caret>cess() {} void b() { process(); } }"), "applyCoupon");
        myFixture.checkResult("class A { void applyCoupon() {} void b() { applyCoupon(); } }");
        assertEquals(1, shown.size());
        assertTrue(shown.getFirst().getContent(), shown.getFirst().getContent().endsWith(": Coupon"));
        assertEquals(List.of("names"), Files.readAllLines(asked));

        press(shown.getFirst());
        waitUntil(() -> shown.size() == 2);
        assertEquals(List.of("names", "terms"), Files.readAllLines(asked));
        // 환불 is not part of the chosen name
        assertTrue(shown.getLast().getContent(), shown.getLast().getContent().endsWith("쿠폰(Coupon): 할인권"));
        assertEquals(3, GlossaryService.getInstance(getProject()).terms().size());
        press(shown.getLast());
        waitUntil(() -> GlossaryService.getInstance(getProject()).terms().size() == 4);
        assertEquals("Coupon", GlossaryService.getInstance(getProject()).terms().getLast().code());
    }

    public void testRenameReportsAWordOnceAndNotForKnownOrTypedNames() throws Exception {
        myFixture.addFileToProject("glossary.md", GLOSSARY);
        AiSettings.getInstance().getState().provider = Provider.CLAUDE;
        claudeWithTerms();
        var shown = notifications();
        choose(openRename("class A { void pro<caret>cess() {} }"), "enrollMember");
        assertEquals("every word is a term or a verb", 0, shown.size());

        // Typed by hand while the suggestions are shown
        LookupImpl lookup = openRename("class B { void pro<caret>cess() {} }");
        waitUntil(() -> !lookup.isCalculating());
        untilRenamed(() -> myFixture.type("applyVoucher\n"));
        myFixture.checkResult("class B { void applyVoucher() {} }");
        assertEquals(0, shown.size());

        choose(openRename("class C { void pro<caret>cess() {} }"), "applyCoupon");
        choose(openRename("class D { void pro<caret>cess() {} }"), "applyCoupon");
        assertEquals(1, shown.size());
    }

    public void testCommonWordsAreNotReported() {
        for (String word : List.of("email", "active", "password", "popular", "2")) assertTrue(word, RenameNewTerms.ordinary(word));
        for (String word : List.of("coupon", "price", "address", "policy")) assertFalse(word, RenameNewTerms.ordinary(word));
    }

    /** With a language pack the IDE calls a method 메서드 or メソッド, so the code decides. */
    public void testRecognizesMethodsFromTheCode() {
        for (String code : List.of("void <caret>apply() {}", "public <T> List<T> <caret>apply (T t) {}", "fun <caret>apply<T>(t: T) {}",
                "def <caret>apply(self):", "func (s *Shop) <caret>Apply(id int) {}", "public Task<int> <caret>Apply() {}", "{ <caret>apply() {} }")) {
            assertTrue(code, declaresMethod(code));
        }
        for (String code : List.of("class <caret>Coupon(val id: Int)", "public record <caret>Coupon(int id) {}", "int <caret>coupon = (1);",
                "class <caret>Coupon {}", "enum A { <caret>ACTIVE(1), B(2) }", "enum class A { <caret>Active(1) }", "String <caret>coupon, b;")) {
            assertFalse(code, declaresMethod(code));
        }
    }

    private static boolean declaresMethod(String code) {
        int offset = code.indexOf("<caret>");
        String text = code.replace("<caret>", ""), name = text.substring(offset).split("\\W")[0];
        return NamingTarget.declaresMethod(text, offset, name);
    }

    public void testRenameReportsNothingWhenTheRenameDidNotHappen() {
        myFixture.addFileToProject("glossary.md", GLOSSARY);
        myFixture.configureByText("A.java", "class A { void pro<caret>cess() {} void other() {} }");
        NamingTarget target = target("");
        target.remember(List.of("applyRefund"), List.of(new Suggestion.NewTerm("", "환불", "Refund", "", "")));
        var shown = notifications();
        // Chosen, but stopped by a conflict or cancelled. Then something else is renamed.
        RenameNewTerms.getInstance(getProject()).chosen(target, "applyRefund");
        var other = ((com.intellij.psi.PsiJavaFile) myFixture.getFile()).getClasses()[0].getMethods()[1];
        untilRenamed(() -> myFixture.renameElement(other, "another"));
        assertEquals(0, shown.size());
        // The wait is over, so a later rename by hand to the same name is not reported either
        var method = ((com.intellij.psi.PsiJavaFile) myFixture.getFile()).getClasses()[0].getMethods()[0];
        untilRenamed(() -> myFixture.renameElement(method, "applyRefund"));
        assertEquals(0, shown.size());
    }

    public void testRenameUsesTermsAlreadyReceived() throws Exception {
        myFixture.addFileToProject("glossary.md", GLOSSARY);
        TemplateManagerImpl.setTemplateTesting(getTestRootDisposable());
        var shown = notifications();
        int kind = 0;
        for (String code : List.of("class A { void pro<caret>cess() {} }", "class Mail<caret>Sender {}", "class A { String ti<caret>tle; }",
                "class A { void b(String ti<caret>tle) {} }", "class A { void b() { String ti<caret>tle = null; } }")) {
            shown.clear();
            myFixture.configureByText("A.java", code);
            String term = "Coupon" + (char) ('A' + kind++);
            target("").remember(List.of("use" + term), List.of(new Suggestion.NewTerm("", "쿠폰", term, "할인권", ""),
                    new Suggestion.NewTerm("", "환불", "Refund", "", "")));
            myFixture.performEditorAction("RenameElement");
            choose((LookupImpl) myFixture.getLookup(), "use" + term);
            assertEquals(code, 1, shown.size());
            assertTrue(shown.getFirst().getContent(), shown.getFirst().getContent().endsWith("쿠폰(" + term + "): 할인권"));
        }
    }

    /** AI suggestions are filled in, appear at once when opened again, and rename when chosen. */
    private void assertRenameRecommends(String before, String after) throws Exception {
        LookupImpl lookup = renameWithAi(true, before);
        waitUntil(() -> !lookup.isCalculating());
        assertEquals("enroll", myFixture.getLookupElementStrings().getLast());
        lookup.hideLookup(true);
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).gotoEnd(true);
        myFixture.performEditorAction("RenameElement");
        LookupImpl again = (LookupImpl) myFixture.getLookup();
        assertFalse(again.isCalculating());
        assertEquals("enroll", myFixture.getLookupElementStrings().getLast());
        again.setCurrentItem(again.getItems().getLast());
        again.finishLookup('\n');
        waitUntil(() -> TemplateManagerImpl.getTemplateState(myFixture.getEditor()) == null);
        myFixture.checkResult(after);
    }

    private LookupImpl renameWithAi(boolean enabled) throws Exception {
        // A method for which the IDE has no name to suggest
        return renameWithAi(enabled, "class A { void pro<caret>cess() {} void b() { process(); } }");
    }

    private LookupImpl renameWithAi(boolean enabled, String code) throws Exception {
        TemplateManagerImpl.setTemplateTesting(getTestRootDisposable());
        AiSettings.Data settings = AiSettings.getInstance().getState();
        settings.provider = Provider.CLAUDE;
        settings.renameAi = enabled;
        if (enabled) settings.agree();
        settings.claudePath = script("""
                read -r line; sleep 0.3
                echo '{"type":"result","structured_output":{"names":["process","enroll"]}}'
                """);
        myFixture.addFileToProject("glossary.md", GLOSSARY);
        myFixture.configureByText("A.java", code);
        myFixture.performEditorAction("RenameElement");
        LookupImpl lookup = (LookupImpl) myFixture.getLookup();
        assertNotNull("the list must open", lookup);
        return lookup;
    }

    private static void waitUntil(java.util.function.BooleanSupplier done) {
        com.intellij.testFramework.PlatformTestUtil.waitWithEventsDispatching("timed out", done::getAsBoolean, 10);
    }

    public void testRenamesAFieldAndItsUsages() {
        myFixture.configureByText("A.java", "class A { int da<caret>ta; int b() { return data; } }");
        assertEquals("field", target("").request().kind());
        assertTrue(target("").apply("price"));
        myFixture.checkResult("class A { int price; int b() { return price; } }");
    }

    /** Only with LIVE_AI=1. */
    public void testLiveClaudeDraftsTheMissingTermOfAChosenName() throws Exception {
        assertDraftsLive(Provider.CLAUDE);
    }

    /** Only with LIVE_AI=1. */
    public void testLiveCodexDraftsTheMissingTermOfAChosenName() throws Exception {
        assertDraftsLive(Provider.CODEX);
    }

    private void assertDraftsLive(Provider provider) throws Exception {
        if (!"1".equals(System.getenv("LIVE_AI"))) return;
        AiSettings.Data settings = AiSettings.getInstance().getState();
        settings.provider = provider;
        settings.claudePath = "";
        settings.codexPath = "";
        myFixture.addFileToProject("glossary.md", GLOSSARY);
        assertDrafts("/** 주문 금액에서 쿠폰 할인액을 뺀다 */ int pro<caret>cess(int total, int off) { return total - off; }", "applyCoupon", "Coupon");
        assertDrafts("int pro<caret>cess(int days) { return days > 3 ? 5000 : 0; }", "calculateNoShowPenalty", "NoShowPenalty");
    }

    private void assertDrafts(String code, String name, String word) throws Exception {
        myFixture.configureByText("A.java", "class A { " + code + " }");
        var meter = new io.github.ubiquitous.ai.UsageLog.Meter(io.github.ubiquitous.ai.UsageLog.Feature.RENAME);
        var terms = AiClient.newTerms(target("").request(), name, List.of(word), GlossaryService.getInstance(getProject()).glossary(),
                meter, new com.intellij.openapi.progress.EmptyProgressIndicator());
        System.out.println("LIVE " + AiSettings.getInstance().getState().provider + " " + meter.total() + " " + terms);
        assertTrue(terms.toString(), terms.stream().anyMatch(term -> term.code().equals(word)));
    }

    /** Calls the signed-in Claude account for real, only with LIVE_AI=1. */
    public void testLiveClaudeSuggestsNames() throws Exception {
        if (!"1".equals(System.getenv("LIVE_AI"))) return;
        AiSettings.Data settings = AiSettings.getInstance().getState();
        settings.provider = Provider.CLAUDE;
        settings.claudePath = "";
        settings.agree();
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
        // Even for the same input, term suggestions are sometimes left out, so ask up to three times
        for (int i = 1; i < 3 && missing.newTerms().isEmpty(); i++) missing = detailsFor(target, coupon);
        Files.writeString(Path.of(System.getProperty("java.io.tmpdir"), "live-ai.txt"),
                "names " + fast + "ms " + known + "\ndetails " + detail + "ms " + missing);
        assertTrue(known.suggestion().names().stream().anyMatch(name -> name.name().toLowerCase().contains("enroll")));
        assertEquals(coupon.suggestion().names().stream().map(Suggestion.Name::name).toList(),
                missing.names().stream().map(Suggestion.Name::name).toList());
        assertFalse(missing.newTerms().isEmpty());
    }

    /**
     * With a Japanese glossary and the English UI, names follow the glossary, reasons are in English and new terms in
     * Japanese.
     */
    public void testLiveClaudeFollowsAJapaneseGlossary() throws Exception {
        if (!"1".equals(System.getenv("LIVE_AI"))) return;
        AiSettings.Data settings = AiSettings.getInstance().getState();
        settings.provider = Provider.CLAUDE;
        settings.claudePath = "";
        settings.language = "en";
        Glossary glossary = new Glossary(io.github.ubiquitous.glossary.GlossaryMarkdown.parse("""
                | 用語 | コード | 説明 | 非推奨 |
                |---|---|---|---|
                | 会員 | Member | 登録した人 | User |
                | 受講申込 | Enrollment | 会員が講座を申し込むこと | Registration |
                | 講座 | Course | 販売する学習商品 | Lecture |
                """));
        myFixture.configureByText("J.java", """
                class CourseService {
                    // 受講申込にクーポンを適用して割引する
                    int pro<caret>cess(int price, long couponId) { return price - find(couponId); }
                    int find(long id) { return 0; }
                }""");
        NamingTarget target = target("");
        AiClient.Names answer = background(() -> AiClient.names(target.request(), glossary, true, METER, new EmptyProgressIndicator()));
        Suggestion details = background(() -> AiClient.details(target.request(), answer, answer.suggestion().names(), glossary, METER,
                new EmptyProgressIndicator()));
        System.out.println("LIVE-JA " + details);
        assertTrue(details.names().stream().allMatch(name -> name.reason().matches("(?s)[^가-힣]*[a-z]{3}[^가-힣]*")));
        assertEquals(List.of("クーポン"), details.newTerms().stream().map(Suggestion.NewTerm::word).toList());
        assertEquals("Coupon", details.newTerms().getFirst().code());
    }

    /** Checks for real that an agreed verb is used for actions it fits and not forced onto others. */
    public void testLiveClaudeUsesAgreedVerbs() throws Exception {
        if (!"1".equals(System.getenv("LIVE_AI"))) return;
        AiSettings.getInstance().getState().provider = Provider.CLAUDE;
        Glossary glossary = new Glossary(io.github.ubiquitous.glossary.GlossaryMarkdown.parse("""
                | 분류 | 명칭 | 영문명 | 설명 |
                |---|---|---|---|
                | 엔티티 | 회원 | Member | 가입한 사람 |
                | 엔티티 | 쿠폰 | Coupon | 결제 금액을 할인하는 권리 |
                | 동사 | 조회 | find | 없을 수 있는 것을 찾는다 |
                | 동사 | 변경 | change | 값을 바꾼다 |
                """));
        String[][] cases = {
                {"// 쿠폰이 없는 회원 목록을 가져온다", "List<Member> get<caret>List()", "find"},
                {"// 회원의 이름을 수정한다", "void up<caret>date(long id, String name)", "change"},
                {"// 회원에게 환영 메일을 보낸다", "void do<caret>It(long id)", ""}};
        List<List<String>> answers = background(() -> {
            List<java.util.concurrent.Callable<List<String>>> asks = new java.util.ArrayList<>();
            for (String[] one : cases) {
                NamingRequest request = com.intellij.openapi.application.ReadAction.computeBlocking(() -> new NamingRequest("method",
                        one[1].replaceAll(".* (\\w+)<caret>(\\w+)\\(.*", "$1$2"), "", "JAVA", "MemberService.java",
                        "class MemberService {\n    " + one[0] + "\n    " + one[1].replace("<caret>", "") + " {}\n}", one[0]));
                asks.add(() -> AiClient.names(request, glossary, METER, new EmptyProgressIndicator()).suggestion().names().stream()
                        .map(Suggestion.Name::name).toList());
            }
            List<List<String>> all = new java.util.ArrayList<>();
            try (var pool = java.util.concurrent.Executors.newFixedThreadPool(3)) {
                for (var answer : pool.invokeAll(asks)) all.add(answer.get());
            } catch (InterruptedException | java.util.concurrent.ExecutionException e) {
                throw new IllegalStateException(e);
            }
            return all;
        });
        System.out.println("LIVE-VERB " + answers);
        for (int i = 0; i < 2; i++) {
            String verb = cases[i][2];
            assertTrue(answers.toString(), answers.get(i).stream().allMatch(name -> name.startsWith(verb)));
        }
        assertTrue(answers.toString(), answers.get(2).stream().noneMatch(name -> name.startsWith("find") || name.startsWith("change")));
    }

    /**
     * Checks for real that methods answering true or false are not forced to start with a team verb, and that rules
     * written by the team are followed.
     */
    public void testLiveClaudeFollowsTeamNamingRules() throws Exception {
        if (!"1".equals(System.getenv("LIVE_AI"))) return;
        AiSettings.getInstance().getState().provider = Provider.CLAUDE;
        List<Term> terms = io.github.ubiquitous.glossary.GlossaryMarkdown.parse("""
                | 분류 | 명칭 | 영문명 | 설명 |
                |---|---|---|---|
                | 엔티티 | 회원 | Member | 가입한 사람 |
                | 엔티티 | 수강신청 | Enrollment | 회원이 강좌를 듣겠다고 신청한 것 |
                | 동사 | 조회 | find | 저장소에서 찾는다 |
                """);
        NamingRequest check = new NamingRequest("method", "process", "", "JAVA", "A.java",
                "class A {\n    // 회원이 이미 수강신청했는지 확인한다\n    boolean process(long memberId) { return repository.exists(memberId); }\n}", "");
        NamingRequest response = new NamingRequest("class", "Data", "", "JAVA", "Data.java",
                "// 회원 정보를 돌려주는 API 응답\nrecord Data(long memberId, String name) {}", "");
        Glossary plain = new Glossary(terms), ruled = new Glossary(terms, "- 참이나 거짓을 답하는 메서드는 check로 시작한다\n- API 응답 클래스는 Response로 끝낸다");
        List<java.util.concurrent.Callable<List<String>>> asks = new java.util.ArrayList<>();
        for (int i = 0; i < 3; i++) for (Object[] one : new Object[][]{{check, plain}, {check, ruled}, {response, ruled}}) {
            asks.add(() -> AiClient.names((NamingRequest) one[0], (Glossary) one[1], METER, new EmptyProgressIndicator()).suggestion()
                    .names().stream().map(Suggestion.Name::name).toList());
        }
        List<List<String>> answers = background(() -> {
            List<List<String>> all = new java.util.ArrayList<>();
            try (var pool = java.util.concurrent.Executors.newFixedThreadPool(3)) {
                for (var answer : pool.invokeAll(asks)) all.add(answer.get());
            }
            return all;
        });
        System.out.println("LIVE-RULES " + answers);
        for (int i = 0; i < answers.size(); i += 3) {
            assertFalse(answers.toString(), answers.get(i).getFirst().startsWith("find"));
            assertTrue(answers.toString(), answers.get(i + 1).stream().allMatch(name -> name.startsWith("check")));
            assertTrue(answers.toString(), answers.get(i + 2).stream().allMatch(name -> name.endsWith("Response")));
        }
    }

    /**
     * Checks for real that Codex does not start a method that answers true or false with find, and still uses a verb for
     * checking when the team agreed on one.
     */
    public void testLiveCodexNamesYesOrNoMethods() throws Exception {
        if (!"1".equals(System.getenv("LIVE_AI"))) return;
        AiSettings.getInstance().getState().provider = Provider.CODEX;
        String table = """
                | 분류 | 명칭 | 영문명 | 설명 |
                |---|---|---|---|
                | 엔티티 | 회원 | Member | 가입한 사람 |
                | 엔티티 | 수강신청 | Enrollment | 회원이 강좌를 듣겠다고 신청한 것 |
                | 동사 | 조회 | find | 저장소에서 찾는다 |
                """;
        NamingRequest check = new NamingRequest("method", "process", "", "JAVA", "A.java",
                "class A {\n    // 회원이 이미 수강신청했는지 확인한다\n    boolean process(long memberId) { return repository.exists(memberId); }\n}", "");
        Glossary find = new Glossary(io.github.ubiquitous.glossary.GlossaryMarkdown.parse(table));
        Glossary both = new Glossary(io.github.ubiquitous.glossary.GlossaryMarkdown.parse(
                table + "| 동사 | 확인 | check | 조건이 맞는지 참이나 거짓으로 답한다 |\n"));
        List<java.util.concurrent.Callable<List<String>>> asks = new java.util.ArrayList<>();
        for (int i = 0; i < 3; i++) for (Glossary glossary : List.of(find, both)) {
            asks.add(() -> AiClient.names(check, glossary, METER, new EmptyProgressIndicator()).suggestion()
                    .names().stream().map(Suggestion.Name::name).toList());
        }
        List<List<String>> answers = background(() -> {
            List<List<String>> all = new java.util.ArrayList<>();
            try (var pool = java.util.concurrent.Executors.newFixedThreadPool(6)) {
                for (var answer : pool.invokeAll(asks)) all.add(answer.get());
            }
            return all;
        });
        System.out.println("LIVE-CODEX " + answers);
        for (int i = 0; i < answers.size(); i += 2) {
            assertTrue(answers.toString(), answers.get(i).stream().noneMatch(name -> name.startsWith("find")));
            assertTrue(answers.toString(), answers.get(i + 1).getFirst().startsWith("check"));
        }
    }

    /** Checks for real that the glossary is followed with ten thousand terms when only related ones are sent. */
    public void testLiveClaudeWorksWithALargeGlossary() throws Exception {
        if (!"1".equals(System.getenv("LIVE_AI"))) return;
        AiSettings.getInstance().getState().provider = Provider.CLAUDE;
        AiSettings.getInstance().getState().agree();
        Glossary large = new Glossary(io.github.ubiquitous.GlossarySearchTest.large(10_000));
        String[][] cases = {
                {"// 회원이 강의를 신청한다", "do<caret>It(long memberId)", "enroll"},
                {"// 후기를 작성한다", "wr<caret>ite(String text)", "review"},
                {"// 욕설을 쓴 사람을 차단한다", "a<caret>ct(long id)", "sanction"},
                {"// 끝낸 사람에게 증명서를 발급한다", "pr<caret>int(long id)", "certificate"}};
        StringBuilder report = new StringBuilder();
        int followed = 0;
        for (String[] one : cases) {
            AiClient.warmUp();
            Thread.sleep(2000);
            myFixture.configureByText("C.java", "class AppService {\n    " + one[0] + "\n    void " + one[1] + " {}\n}");
            NamingTarget target = target("");
            long start = System.nanoTime();
            AiClient.Names answer = background(() -> AiClient.names(target.request(), large, METER, new EmptyProgressIndicator()));
            long took = (System.nanoTime() - start) / 1_000_000;
            List<String> names = answer.suggestion().names().stream().map(Suggestion.Name::name).toList();
            if (names.stream().anyMatch(name -> name.toLowerCase().contains(one[2]))) followed++;
            report.append(one[0]).append(' ').append(took).append("ms ").append(names).append('\n');
        }
        Files.writeString(Path.of(System.getProperty("java.io.tmpdir"), "live-large.txt"), report);
        assertTrue(report.toString(), followed >= 3);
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
        return background(() -> AiClient.names(target.request(), GLOSSARY_TERMS, true, METER, new EmptyProgressIndicator()));
    }

    private Suggestion details(AiClient.Names names) throws Exception {
        return detailsFor(target(""), names);
    }

    private static Suggestion detailsFor(NamingTarget target, AiClient.Names names) throws Exception {
        return background(() -> AiClient.details(target.request(), names, names.suggestion().names(), GLOSSARY_TERMS, METER,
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
        fail("an error was expected");
    }

    private String script(String body) throws Exception {
        Path script = Files.createTempFile("fake-ai", ".sh");
        Files.writeString(script, "#!/bin/sh\n" + body);
        assertTrue(script.toFile().setExecutable(true));
        script.toFile().deleteOnExit();
        return script.toString();
    }

    @Override
    protected void tearDown() throws Exception {
        AiSettings.getInstance().loadState(new AiSettings.Data());
        // Tests share the same project
        io.github.ubiquitous.rename.RecentSuggestions.getInstance(getProject()).clear();
        RenameNewTerms.getInstance(getProject()).clear();
        super.tearDown();
    }
}
