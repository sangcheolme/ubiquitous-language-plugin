package io.github.ubiquitous.action;

import com.intellij.codeInsight.lookup.LookupElementPresentation;
import com.intellij.codeInsight.lookup.LookupManager;
import com.intellij.codeInsight.lookup.impl.LookupImpl;
import com.intellij.codeInsight.template.impl.TemplateManagerImpl;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.Notifications;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.refactoring.introduce.inplace.AbstractInplaceIntroducer;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase;
import io.github.ubiquitous.ai.Provider;
import io.github.ubiquitous.rename.RecentSuggestions;
import io.github.ubiquitous.settings.AiSettings;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public class ExtractedNamesTest extends LightJavaCodeInsightFixtureTestCase {

    private static final String GLOSSARY = """
            | 용어 | 코드 | 설명 |
            |---|---|---|
            | 마진 | Margin | 판매가에서 원가를 뺀 금액 |
            | Customer | Party | 거래 상대 |
            """;
    private static final String CODE = "class A { int price; int b(int cost) { return <selection>price - cost</selection>; } }";

    /** Each line is one request sent to the AI. */
    private Path asked;
    private final List<Notification> shown = new ArrayList<>();

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        TemplateManagerImpl.setTemplateTesting(getTestRootDisposable());
        asked = Files.createTempFile("asked", "");
        Path script = Files.createTempFile("claude", ".sh");
        Files.writeString(script, """
                #!/bin/sh
                read -r line; printf '%%s\\n' "$line" >> %s; sleep 0.2
                echo '{"type":"result","structured_output":{"names":["margin","applyCoupon"]}}'
                """.formatted(asked));
        assertTrue(script.toFile().setExecutable(true));
        script.toFile().deleteOnExit();
        asked.toFile().deleteOnExit();
        AiSettings.Data settings = AiSettings.getInstance().getState();
        settings.provider = Provider.CLAUDE;
        settings.standby = false;
        settings.claudePath = script.toString();
        settings.extractAi = settings.extractAiAnswered = true;
        settings.agree();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                shown.add(notification);
            }
        });
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            var editor = myFixture.getEditor();
            var state = editor == null ? null : TemplateManagerImpl.getTemplateState(editor);
            if (state != null) state.gotoEnd(true);
            AiSettings.getInstance().loadState(new AiSettings.Data());
            RecentSuggestions.getInstance(getProject()).clear();
            RenameNewTerms.getInstance(getProject()).clear();
            RenameRecommender.clear(getProject());
        } finally {
            super.tearDown();
        }
    }

    public void testSuggestsAVariableName() throws Exception {
        assertExtracts("IntroduceVariable", CODE, "margin",
                "class A { int price; int b(int cost) { int margin = price - cost; return margin; } }");
    }

    public void testSuggestsAFieldName() throws Exception {
        assertExtracts("IntroduceField", CODE, "margin",
                "class A { int price; private int margin; int b(int cost) { margin = price - cost; return margin; } }");
    }

    public void testSuggestsAConstantName() throws Exception {
        assertExtracts("IntroduceConstant", "class A { int b() { return <selection>30 * 24</selection>; } }", "margin",
                "class A { public static final int margin = 30 * 24; int b() { return margin; } }");
    }

    public void testSuggestsAParameterName() throws Exception {
        assertExtracts("IntroduceParameter", "class A { int price; int b() { return <selection>price - 1</selection>; } }", "margin",
                "class A { int price; int b(int margin) { return margin; } }");
    }

    public void testSuggestsAMethodName() throws Exception {
        assertExtracts("ExtractMethod", CODE, "margin",
                "class A { int price; int b(int cost) { return margin(cost); } private int margin(int cost) { return price - cost; } }");
    }

    /** The IDE suggests several names when the result goes into a variable, and then it opens the list by itself. */
    public void testSuggestsAMethodNameWhenTheResultIsKeptInAVariable() throws Exception {
        assertExtracts("ExtractMethod",
                "class A { int b(int price, int cost) { <selection>int m = price - cost;</selection> return m; } }", "margin",
                "class A { int b(int price, int cost) { int m = margin(price, cost); return m; } "
                        + "private static int margin(int price, int cost) { int m = price - cost; return m; } }");
    }

    public void testAddsGlossaryNamesToSeveralMethodNamesOfTheIde() throws Exception {
        AiSettings.getInstance().getState().extractAi = false;
        LookupImpl lookup = extract("ExtractMethod",
                "class A { Object b(Object a) { <selection>Object customer = a.toString();</selection> return customer; } }");
        List<String> names = lookup.getItems().stream().map(item -> item.getLookupString()).toList();
        assertTrue(names.toString(), names.containsAll(List.of("getCustomer", "getParty")));
        assertEquals(0, Files.size(asked));
    }

    private void assertExtracts(String action, String before, String name, String after) throws Exception {
        LookupImpl lookup = extract(action, before);
        assertNotNull("the list must open", lookup);
        waitForNames(lookup);
        var item = lookup.getItems().stream().filter(each -> each.getLookupString().equals(name)).findFirst().orElseThrow();
        assertEquals("AI 추천", LookupElementPresentation.renderElement(item).getTypeText());
        lookup.setCurrentItem(item);
        lookup.finishLookup('\n');
        waitUntil(() -> TemplateManagerImpl.getTemplateState(myFixture.getEditor()) == null);
        assertEquals(after.replaceAll("\\s+", ""), myFixture.getEditor().getDocument().getText().replaceAll("\\s+", ""));
        List<String> requests = Files.readAllLines(asked);
        assertEquals(1, requests.size());
        assertTrue(requests.getFirst(), requests.getFirst().contains("Placeholder name: "));
        assertFalse(requests.getFirst(), requests.getFirst().contains("Current name: "));
    }

    public void testEnterKeepsTheNameOfAMethodTypedByHand() {
        LookupImpl lookup = extract("ExtractMethod", CODE);
        waitForNames(lookup);
        myFixture.type("typed\n");
        waitUntil(() -> TemplateManagerImpl.getTemplateState(myFixture.getEditor()) == null);
        String text = myFixture.getEditor().getDocument().getText();
        assertTrue(text, text.contains("return typed(cost)") && text.contains("int typed(int cost)"));
    }

    public void testReportsWordsMissingFromTheGlossary() {
        LookupImpl lookup = extract("ExtractMethod", CODE);
        waitForNames(lookup);
        lookup.setCurrentItem(lookup.getItems().getLast());
        lookup.finishLookup('\n');
        waitUntil(() -> !shown.isEmpty());
        assertTrue(shown.getFirst().getContent(), shown.getFirst().getContent().endsWith(": Coupon"));
    }

    public void testDoesNotAskTwiceWhenAnOptionRestartsTheList() throws Exception {
        LookupImpl lookup = extract("IntroduceField", CODE);
        waitForNames(lookup);
        AbstractInplaceIntroducer.getActiveIntroducer(myFixture.getEditor()).restartInplaceIntroduceTemplate();
        dispatch();
        waitUntil(() -> activeLookup() != null && activeLookup() != lookup);
        waitForNames(activeLookup());
        assertEquals(1, Files.readAllLines(asked).size());
        CommandProcessor.getInstance().executeCommand(getProject(),
                () -> TemplateManagerImpl.getTemplateState(myFixture.getEditor()).gotoEnd(true), "", null);
    }

    /** Before 0.25 the names for the renamed method appeared in the list of the next extracted variable. */
    public void testDoesNotShowNamesOfAnEarlierRename() throws Exception {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        settings.extractAi = false;
        settings.renameAi = settings.renameAiAnswered = true;
        myFixture.addFileToProject("glossary.md", GLOSSARY);
        myFixture.configureByText("A.java", "class A { void pro<caret>cess() {} }");
        myFixture.performEditorAction("RenameElement");
        waitForNames(activeLookup());
        activeLookup().hideLookup(true);
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).gotoEnd(true);
        dispatch();

        myFixture.configureByText("B.java", CODE.replace("class A", "class B"));
        perform("IntroduceVariable");
        PlatformTestUtil.waitForAlarm(600);
        assertEquals(1, Files.readAllLines(asked).size());
        assertFalse(myFixture.getLookupElementStrings().contains("margin"));
    }

    public void testUsesTheGlossaryWithoutTheAi() throws Exception {
        AiSettings.getInstance().getState().extractAi = false;
        LookupImpl lookup = extract("IntroduceVariable",
                "class A { Object findCustomer() { return null; } void b() { <selection>findCustomer()</selection>; } }");
        List<String> names = lookup.getItems().stream().map(item -> item.getLookupString()).toList();
        assertTrue(names.toString(), names.contains("party"));
        lookup.setCurrentItem(lookup.getItems().get(names.indexOf("party")));
        lookup.finishLookup('\n');
        waitUntil(() -> TemplateManagerImpl.getTemplateState(myFixture.getEditor()) == null);
        assertTrue(myFixture.getEditor().getDocument().getText().contains("Object party = findCustomer()"));
        assertEquals(0, Files.size(asked));
    }

    public void testAsksOnceBeforeSendingCode() throws Exception {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        settings.extractAi = settings.extractAiAnswered = false;
        for (String action : List.of("ExtractMethod", "IntroduceVariable")) {
            extract(action, CODE);
            TemplateManagerImpl.getTemplateState(myFixture.getEditor()).gotoEnd(true);
            dispatch();
        }
        assertEquals(1, shown.size());
        assertEquals(0, Files.size(asked));
        assertFalse(settings.extractAi);
        ((NotificationAction) shown.getFirst().getActions().getFirst())
                .actionPerformed(TestActionEvent.createTestEvent(), shown.getFirst());
        assertTrue(settings.extractAi && settings.extractAiAnswered);
        assertFalse("this answer is not about Rename", settings.renameAi || settings.renameAiAnswered);
    }

    public void testDoesNothingWithoutAGlossaryOrAfterDecliningForRename() throws Exception {
        myFixture.configureByText("A.java", CODE);
        perform("ExtractMethod");
        assertNull(activeLookup());
        TemplateManagerImpl.getTemplateState(myFixture.getEditor()).gotoEnd(true);

        AiSettings.Data settings = AiSettings.getInstance().getState();
        settings.extractAi = settings.extractAiAnswered = false;
        settings.renameAiAnswered = true;
        assertNull(extract("ExtractMethod", CODE));
        assertEquals(0, shown.size());
        assertEquals(0, Files.size(asked));
    }

    public void testLiveClaudeNamesExtractedCode() throws Exception {
        if (!"1".equals(System.getenv("LIVE_AI"))) return;
        AiSettings.getInstance().getState().claudePath = "";
        String code = """
                class OrderService {
                    int total(Order order) {
                        return <selection>order.price - order.cost</selection>;
                    }
                }
                class Order { int price; int cost; }
                """;
        for (String action : List.of("IntroduceVariable", "ExtractMethod")) {
            LookupImpl lookup = extract(action, code);
            String placeholder = lookup.getItems().getFirst().getLookupString();
            PlatformTestUtil.waitWithEventsDispatching("no answer", () -> !lookup.isCalculating(), 60);
            List<String> names = lookup.getItems().stream()
                    .filter(item -> "AI 추천".equals(LookupElementPresentation.renderElement(item).getTypeText()))
                    .map(item -> item.getLookupString()).toList();
            System.out.println("LIVE " + action + " " + placeholder + " -> " + names);
            assertTrue(names.toString(), names.stream().anyMatch(name -> name.toLowerCase(java.util.Locale.ROOT).contains("margin")));
            TemplateManagerImpl.getTemplateState(myFixture.getEditor()).gotoEnd(true);
            dispatch();
        }
    }

    private LookupImpl extract(String action, String code) {
        if (myFixture.findFileInTempDir("glossary.md") == null) myFixture.addFileToProject("glossary.md", GLOSSARY);
        myFixture.configureByText("A.java", code);
        perform(action);
        return activeLookup();
    }

    /** Methods are extracted in the background. */
    private void perform(String action) {
        myFixture.performEditorAction(action);
        waitUntil(() -> TemplateManagerImpl.getTemplateState(myFixture.getEditor()) != null);
        dispatch();
    }

    private LookupImpl activeLookup() {
        return (LookupImpl) LookupManager.getActiveLookup(myFixture.getEditor());
    }

    private static void dispatch() {
        for (int i = 0; i < 3; i++) PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    }

    private static void waitForNames(LookupImpl lookup) {
        waitUntil(() -> !lookup.isCalculating()
                && lookup.getItems().stream().anyMatch(item -> item.getLookupString().equals("applyCoupon")));
    }

    private static void waitUntil(java.util.function.BooleanSupplier done) {
        PlatformTestUtil.waitWithEventsDispatching("timed out", done::getAsBoolean, 10);
    }
}
