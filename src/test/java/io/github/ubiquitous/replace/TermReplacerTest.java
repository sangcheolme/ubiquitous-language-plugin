package io.github.ubiquitous.replace;

import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.notification.Notifications;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.ProjectFiles;
import io.github.ubiquitous.ai.Provider;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.settings.AiSettings;

import java.util.ArrayList;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class TermReplacerTest extends LightJavaCodeInsightFixtureTestCase {

    private static final TermChange CHANGE = new TermChange("Vendor", "Party", "거래처");
    private static final List<Term> TERMS = List.of(new Term("거래처", "Party", "함께 일하는 회사"));

    public void testFindsStylesAndPluralsButNotOtherWords() {
        var order = new TermChange("SalesOrder", "x", "").pattern();
        for (String text : List.of("SalesOrder", "getSalesOrders", "salesOrderId", "SALES_ORDER", "SALES_ORDERS", "sales-order",
                "sales_order"))
            assertTrue(text, order.matcher(text).find());
        var word = new TermChange("Order", "x", "").pattern();
        for (String text : List.of("border", "BORDER", "Orderly", "reorder")) assertFalse(text, word.matcher(text).find());
        for (String text : List.of("createOrder", "orders", "ORDER_ID", "order")) assertTrue(text, word.matcher(text).find());
        assertTrue(new TermChange("Party", "x", "").pattern().matcher("findParties").find());
        assertTrue(new TermChange("권한 그룹", "x", "").pattern().matcher("권한그룹을 만든다").find());
    }

    private Map<String, ProjectCopy.Source> project() {
        myFixture.addFileToProject("app/Vendor.java", "package app;\npublic class Vendor {}\n");
        myFixture.addFileToProject("app/Shop.java", "package app;\nclass Shop { Vendor vendor; }\n");
        myFixture.addFileToProject("app/Other.java", "package app;\nclass Other {}\n");
        myFixture.addFileToProject("glossary.md", "| 한국어 | 영어 |\n|---|---|\n| 협력사 | Vendor |\n");
        myFixture.addFileToProject(".env", "VENDOR=secret\n");
        return ProjectCopy.find(getProject(), CHANGE);
    }

    public void testEditsOnlyTheCopyAndUndoesAfterApplying() throws Exception {
        Map<String, ProjectCopy.Source> sources = project();
        assertEquals(Set.of("app/Vendor.java", "app/Shop.java"), sources.keySet());
        AiSettings.Data settings = AiSettings.getInstance().getState();
        settings.provider = Provider.CLAUDE;
        settings.claudePath = script("""
                read -r line
                case "$*" in *'Read,Edit,Grep,Glob'*acceptEdits*) ;; *) exit 3;; esac
                for f in app/*.java; do sed -i.bak 's/Vendor/Party/g;s/vendor/party/g' "$f"; rm "$f.bak"; done
                echo '{"type":"result","structured_output":{"renames":[{"file":"app/Vendor.java","name":"Party.java"},{"file":"app/Shop.java","name":"../x.java"}],"skipped":[{"file":"db/a.sql","text":"","reason":"r"}]}}'
                """);
        ProjectCopy.Result result = TermReplacer.run(CHANGE, sources, TERMS, new EmptyProgressIndicator());
        assertEquals(2, result.changes().size());
        assertEquals(List.of("db/a.sql: r"), result.skipped());
        // A file with an invalid new name is not renamed, so it is not checked
        assertEquals(List.of(), result.leftovers());
        assertEquals("Vendor.java", sources.get("app/Vendor.java").file().getName());

        assertEquals(List.of(), ProjectCopy.apply(getProject(), result.changes(), undone -> {}));
        var shop = sources.get("app/Shop.java").file();
        assertEquals("Shop.java", shop.getName());
        assertEquals("package app;\nclass Shop { Party party; }\n", VfsUtilCore.loadText(shop));
        assertEquals("Party.java", sources.get("app/Vendor.java").file().getName());

        TestDialog old = TestDialogManager.setTestDialog(TestDialog.OK);
        try {
            UndoManager.getInstance(getProject()).undo(null);
        } finally {
            TestDialogManager.setTestDialog(old);
        }
        assertEquals("Vendor.java", sources.get("app/Vendor.java").file().getName());
        com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().saveAllDocuments();
        assertEquals("package app;\nclass Shop { Vendor vendor; }\n", VfsUtilCore.loadText(shop));
    }

    public void testOffersToMatchTheGlossaryAfterUndoAndRedo() throws Exception {
        myFixture.addFileToProject("glossary.md", "| 한국어 | 영어 |\n|---|---|\n| 협력사 | Party |\n| 행사 | Event |\n");
        var file = myFixture.addFileToProject("Shop.java", "class Shop { Vendor vendor; }\n").getVirtualFile();
        TermChange change = new TermChange("Vendor", "Party", "협력사");
        List<Notification> shown = new ArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(Notification notification) {
                shown.add(notification);
            }
        });
        GlossaryService glossary = GlossaryService.getInstance(getProject());
        assertEquals(List.of(), ProjectCopy.apply(getProject(), List.of(new ProjectCopy.Change(file, "Shop.java",
                "class Shop { Vendor vendor; }\n", "class Shop { Party party; }\n", null)), new GlossaryFollowUp(getProject(), change)));
        TestDialog old = TestDialogManager.setTestDialog(TestDialog.OK);
        try {
            UndoManager.getInstance(getProject()).undo(null);
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
            assertEquals(1, shown.size());
            // The glossary changes only when the user asks
            assertEquals("Party", glossary.terms().getFirst().code());
            press(shown.getFirst());
            assertEquals(List.of("Vendor", "Event"), glossary.terms().stream().map(Term::code).toList());
        } finally {
            TestDialogManager.setTestDialog(old);
        }

        // Nothing to offer when the glossary already matches the code
        new GlossaryFollowUp(getProject(), change).accept(true);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals(1, shown.size());
        new GlossaryFollowUp(getProject(), change).accept(false);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        press(shown.getLast());
        assertEquals("Party", glossary.terms().getFirst().code());
    }

    private static void press(Notification notification) {
        ((NotificationAction) notification.getActions().getFirst()).actionPerformed(TestActionEvent.createTestEvent(), notification);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    }

    public void testRetriesMissedPlacesAndReportsTheRest() throws Exception {
        Map<String, ProjectCopy.Source> sources = project();
        AiSettings.Data settings = AiSettings.getInstance().getState();
        settings.provider = Provider.CLAUDE;
        String shopOnly = "sed -i.bak 's/Vendor/Party/g;s/vendor/party/g' app/Shop.java; rm app/Shop.java.bak\n"
                + "echo '{\"type\":\"result\",\"structured_output\":{\"renames\":[],\"skipped\":[]}}'\n";
        settings.claudePath = script("read -r line\n" + shopOnly);
        ProjectCopy.Result missed = TermReplacer.run(CHANGE, sources, TERMS, new EmptyProgressIndicator());
        assertEquals(List.of("app/Vendor.java:2: public class Vendor {}", "app/Vendor.java: 파일 이름"), missed.leftovers());

        settings.claudePath = script("""
                read -r line
                case "$line" in *'app/Vendor.java:2: public class Vendor'*)
                  sed -i.bak 's/Vendor/Party/g' app/Vendor.java; rm app/Vendor.java.bak
                  echo '{"type":"result","structured_output":{"renames":[{"file":"./app/Vendor.java","name":"Party.java"}],"skipped":[]}}'; exit 0;;
                esac
                """ + shopOnly);
        ProjectCopy.Result fixed = TermReplacer.run(CHANGE, sources, TERMS, new EmptyProgressIndicator());
        assertEquals(List.of(), fixed.leftovers());
        assertEquals(2, fixed.changes().size());
    }

    public void testSkipsOnlyLinesLeftOnPurpose() throws Exception {
        myFixture.addFileToProject("Shop.java", "class Shop {\n    Vendor a;\n    Vendor b;\n}\n");
        myFixture.addFileToProject("V1.sql", "create table vendor (id int);\n");
        try (ProjectCopy copy = ProjectCopy.create(ProjectCopy.find(getProject(), CHANGE))) {
            copy.answer("""
                    {"renames":[],"skipped":[{"file":"Shop.java","text":"Vendor a;","reason":"r"},{"file":"V1.sql","text":"","reason":"m"}]}""");
            assertEquals(List.of("Shop.java:3: Vendor b;"), copy.leftovers(CHANGE.pattern()));
            // An edited file needs a reason for each line
            Files.writeString(copy.dir().resolve("V1.sql"), "create table vendor (id bigint);\n");
            assertEquals(2, copy.leftovers(CHANGE.pattern()).size());
        }
    }

    public void testDoesNotSendSecretFiles() {
        for (String name : List.of(".env.local", "credentials.json", "client_secret_1.json", "application-secret.yml", ".npmrc",
                "server.PEM", "prod.tfvars", "prod.env", "app.env.local", ".dev.vars", "auth.json", "kubeconfig", "kubeconfig.yaml",
                "local.properties", "google-oauth.properties", "terraform.tfvars.json"))
            assertTrue(name, ProjectFiles.isSecret(name));
        for (String name : List.of("SecretService.java", "secrets.ts", "application.yml", "Environment.java", "monkey.json", "vite-env.d.ts",
                "author.json", "AuthService.java", "auth.ts", "gradle.properties"))
            assertFalse(name, ProjectFiles.isSecret(name));
    }

    public void testRecognizesPasswordsInSettings() {
        for (String text : List.of("spring:\n  datasource:\n    password: s3cr3t!\n", "jwt.secret-key=abcd1234", "\"apiKey\": \"AIza123\",",
                "url: jdbc://app:pass1234@db/shop", "<password>hunter22</password>", "- DB_PASSWORD=hunter22",
                "{\"user\":\"a\",\"password\":\"hunter22\"}", "<property name=\"password\" value=\"hunter22\"/>",
                "<property value=\"hunter22\" name=\"db.password\"/>", "<add key=\"ApiKey\" value=\"ab12cd34\" />",
                "url: jdbc:mysql://h/db?user=a&password=hunter22", "- name: DB_PASSWORD\n  value: hunter22",
                "{\"name\": \"DB_PASSWORD\", \"value\": \"hunter22\"}", "password: $ecret99", "password=#abc1234", "password: '$1$abc'",
                "aws_access_key_id = abcd1234", "key: AKIAABCDEFGHIJKLMNOP", "password: |\n  hunter22\n", "password: 12345678",
                "ENV DB_PASSWORD hunter22", "variable \"db_password\" {\n  default = \"hunter22\"\n}", "DB_PASSWORD_PROD=hunter22",
                "redis://:hunter22@host"))
            assertTrue(text, ProjectFiles.mayHoldSecret("application.yml", text));
        for (String text : List.of("password: ${DB_PASSWORD}", "password:\n  min-length: 8", "login.password=Password", "token: \"%s\"",
                "password.help=Use a long password", "secret: ENC(abcd)", "url: https://example.com:8080/a@b", "token-ttl: 3600s",
                "password: $DB_PASSWORD", "password: #{db.password}", "password: # set in production", "password:", "max-token: 4096",
                "password=Enter your password", "\"password\": \"비밀번호\"", "secret: {{ .Values.secret }}",
                "- name: DB_PASSWORD\n  valueFrom:",
                "token: null", "password.key=user.password"))
            assertFalse(text, ProjectFiles.mayHoldSecret("application.yml", text));
        for (String text : List.of("PASSWORD = \"hunter22\"", "const password: string = 'hunter22';", "conf[\"password\"] = \"hunter22\"",
                "os.getenv(\"DB_PASSWORD\", \"hunter22\")", "CREATE USER a PASSWORD 'hunter22'"))
            assertTrue(text, ProjectFiles.mayHoldSecret("settings.py", text));
        assertTrue(ProjectFiles.mayHoldSecret("deploy.sh", "mysql --password hunter22"));
        assertTrue(ProjectFiles.mayHoldSecret("deploy.sh", "export DB_PASSWORD=hunter22"));
        for (String text : List.of("password = request", "if (password == \"abcd1\")", "List.of(\"password\", \"username\")",
                "String password = \"user.password\";", "token = next();", "password: string;", "String token = \"access_token\";"))
            assertFalse(text, ProjectFiles.mayHoldSecret("Login.java", text));
        assertTrue(ProjectFiles.mayHoldSecret("Key.java", "\"-----BEGIN RSA PRIVATE KEY-----"));
    }

    public void testStrangeFilesDoNotSlowDownTheCheck() {
        long start = System.nanoTime();
        for (String part : List.of("\n", "-", " ", "\t\n", "a", "password", "password ", "password:",
                "password\"", "password=\"", "token\n",
                "value=\"a\" name=\"", "://a:", "eyJ", "password > ", "\"password\" { ")) {
            ProjectFiles.mayHoldSecret("a.yml", part.repeat(1_000_000 / part.length()));
        }
        long millis = (System.nanoTime() - start) / 1_000_000;
        System.out.println("SECRETS-16MB " + millis + "ms");
        // Usually 3 to 5 seconds. Backtracking would take far longer, and a CI server can be slow.
        assertTrue(millis + "ms", millis < 60_000);
    }

    public void testListsEveryFileAndDoesNotSelectOnesWithPasswords() {
        myFixture.addFileToProject("A.java", "class Vendor {}");
        myFixture.addFileToProject("application.yml", "vendor:\n  password: hunter22\n");
        myFixture.addFileToProject("menu.yml", "vendor: 1\n");
        myFixture.addFileToProject(".aws/config", "vendor = 1\n");
        myFixture.addFileToProject("locales/en/auth.json", "{\"vendor\": \"Vendor sign-in\"}");
        // The folder of translations does not make other secret files safe
        myFixture.addFileToProject("services/messages/secrets.yml", "vendor: 1\n");
        myFixture.addFileToProject("messages/config/credentials.json", "{\"vendor\": 1}");
        myFixture.addFileToProject("app/oauth.json", "{\"vendor\": 1}");
        List<String> secret = new java.util.ArrayList<>();
        Map<String, ProjectCopy.Source> sources = ProjectCopy.find(getProject(), CHANGE, secret);
        assertEquals(Set.of("A.java", "application.yml", "menu.yml", "locales/en/auth.json"), sources.keySet());
        assertEquals(Set.of(".aws/config", "services/messages/secrets.yml", "messages/config/credentials.json", "app/oauth.json"),
                Set.copyOf(secret));
        secret.removeIf(path -> !path.equals(".aws/config"));
        sources.remove("locales/en/auth.json");
        assertTrue(ProjectFiles.mayHoldSecret("application.yml", sources.get("application.yml").text()));
        SendDialog dialog = new SendDialog(getProject(), CHANGE, sources, Set.of("application.yml"), secret);
        try {
            assertEquals(Set.of("A.java", "menu.yml"), dialog.selected().keySet());
            assertEquals(List.of("application.yml", ".aws/config"), dialog.unsent());
            var list = com.intellij.util.ui.UIUtil.findComponentOfType(dialog.createCenterPanel(), com.intellij.ui.CheckBoxList.class);
            assertEquals(List.of("application.yml", "menu.yml", "A.java"),
                    java.util.stream.IntStream.range(0, 3).mapToObj(list::getItemAt).toList());
        } finally {
            dialog.close(0);
        }
    }

    public void testReviewShowsFilesThatWereNotSent() {
        List<String> notes = ReviewDialog.notes(new ProjectCopy.Result(List.of(), List.of(), List.of(), List.of())
                .withUnsent(List.of("app.yml")));
        assertEquals(2, notes.size());
        assertTrue(notes.getFirst(), notes.getFirst().contains("보내지 않아"));
        assertEquals("- app.yml", notes.getLast());
    }

    public void testSkipsFilesChangedInTheMeantime() {
        var file = myFixture.addFileToProject("A.java", "class A {}").getVirtualFile();
        var change = new ProjectCopy.Change(file, "A.java", "class Old {}", "class B {}", "B.java");
        assertEquals(1, ProjectCopy.apply(getProject(), List.of(change), undone -> {}).size());
        assertEquals("A.java", file.getName());
    }

    /** Calls the signed-in Claude account for real, only with LIVE_AI=1. */
    public void testLiveClaudeReplacesATerm() throws Exception {
        if (!"1".equals(System.getenv("LIVE_AI"))) return;
        myFixture.addFileToProject("app/Vendor.java", """
                package app;
                import jakarta.persistence.*;
                /** 거래처(vendor) 정보. */
                @Entity
                public class Vendor {
                    @Id private Long id;
                    private String vendorName;
                    public String getVendorName() { return vendorName; }
                }
                """);
        myFixture.addFileToProject("app/VendorService.java", """
                package app;
                import java.util.*;
                public class VendorService {
                    private static final int MAX_VENDORS = 10;
                    private final List<Vendor> vendors = new ArrayList<>();
                    public void addVendor(Vendor vendor) { if (vendors.size() < MAX_VENDORS) vendors.add(vendor); }
                    public String name(Vendor vendor) { return vendor.getVendorName(); }
                }
                """);
        myFixture.addFileToProject("db/V1__init.sql", "create table vendor (id bigint primary key, vendor_name varchar(50));\n");
        AiSettings.Data settings = AiSettings.getInstance().getState();
        settings.provider = Provider.CLAUDE;
        settings.claudePath = "";
        long start = System.nanoTime();
        ProjectCopy.Result result = TermReplacer.run(CHANGE, ProjectCopy.find(getProject(), CHANGE), TERMS, new EmptyProgressIndicator());
        System.out.println("LIVE " + (System.nanoTime() - start) / 1_000_000 + "ms skipped=" + result.skipped());
        for (var change : result.changes()) System.out.println("LIVE " + change.path() + " -> " + change.newName() + "\n" + change.after());
        assertEquals(Set.of("app/Vendor.java", "app/VendorService.java"),
                result.changes().stream().map(ProjectCopy.Change::path).collect(java.util.stream.Collectors.toSet()));
        for (var change : result.changes()) {
            assertTrue(change.newName().startsWith("Party"));
            assertTrue(change.after().contains("getPartyName"));
        }
        // Only the English was changed, so the Korean must stay
        assertTrue(result.changes().stream().anyMatch(change -> change.after().contains("거래처(party) 정보")));
    }

    public void testLiveClaudeReplacesOnlyTheKoreanSpelling() throws Exception {
        if (!"1".equals(System.getenv("LIVE_AI"))) return;
        myFixture.addFileToProject("app/VendorService.java", """
                package app;
                /** 거래처를 관리한다. 거래처는 중복될 수 없다. */
                public class VendorService {
                    void add(Vendor vendor) { throw new IllegalStateException("거래처가 너무 많습니다."); }
                }
                """);
        AiSettings.Data settings = AiSettings.getInstance().getState();
        settings.provider = Provider.CLAUDE;
        settings.claudePath = "";
        TermChange change = new TermChange("거래처", "협력업체", "Vendor");
        ProjectCopy.Result result = TermReplacer.run(change, ProjectCopy.find(getProject(), change),
                List.of(new Term("협력업체", "Vendor", "")), new EmptyProgressIndicator());
        assertEquals("""
                package app;
                /** 협력업체를 관리한다. 협력업체는 중복될 수 없다. */
                public class VendorService {
                    void add(Vendor vendor) { throw new IllegalStateException("협력업체가 너무 많습니다."); }
                }
                """, result.changes().getFirst().after());
        assertNull(result.changes().getFirst().newName());
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            AiSettings.getInstance().loadState(new AiSettings.Data());
        } finally {
            super.tearDown();
        }
    }

    private static String script(String body) throws Exception {
        Path script = Files.createTempFile("fake", ".sh");
        Files.writeString(script, "#!/bin/sh\n" + body);
        assertTrue(script.toFile().setExecutable(true));
        return script.toString();
    }
}
