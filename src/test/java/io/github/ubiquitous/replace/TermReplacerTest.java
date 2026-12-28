package io.github.ubiquitous.replace;

import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import io.github.ubiquitous.ProjectFiles;
import io.github.ubiquitous.ai.Provider;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.settings.AiSettings;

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

        assertEquals(List.of(), ProjectCopy.apply(getProject(), result.changes()));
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
                "url: jdbc://app:pass1234@db/shop", "<password>hunter22</password>", "- DB_PASSWORD=hunter22"))
            assertTrue(text, ProjectFiles.mayHoldSecret("application.yml", text));
        for (String text : List.of("password: ${DB_PASSWORD}", "password:\n  min-length: 8", "login.password=Password", "token: \"%s\"",
                "password.help=Use a long password", "secret: ENC(abcd)", "url: https://example.com:8080/a@b", "token-ttl: 3600s"))
            assertFalse(text, ProjectFiles.mayHoldSecret("application.yml", text));
        assertFalse(ProjectFiles.mayHoldSecret("Login.java", "password = request"));
        assertTrue(ProjectFiles.mayHoldSecret("Key.java", "\"-----BEGIN RSA PRIVATE KEY-----"));
    }

    public void testListsEveryFileAndDoesNotSelectOnesWithPasswords() {
        myFixture.addFileToProject("A.java", "class Vendor {}");
        myFixture.addFileToProject("application.yml", "vendor:\n  password: hunter22\n");
        myFixture.addFileToProject("menu.yml", "vendor: 1\n");
        myFixture.addFileToProject(".aws/config", "vendor = 1\n");
        Map<String, ProjectCopy.Source> sources = ProjectCopy.find(getProject(), CHANGE);
        assertEquals(Set.of("A.java", "application.yml", "menu.yml"), sources.keySet());
        SendDialog dialog = new SendDialog(getProject(), CHANGE, sources);
        try {
            assertEquals(Set.of("A.java", "menu.yml"), dialog.selected().keySet());
            var list = com.intellij.util.ui.UIUtil.findComponentOfType(dialog.createCenterPanel(), com.intellij.ui.CheckBoxList.class);
            assertEquals(List.of("application.yml", "menu.yml", "A.java"),
                    java.util.stream.IntStream.range(0, 3).mapToObj(list::getItemAt).toList());
        } finally {
            dialog.close(0);
        }
    }

    public void testSkipsFilesChangedInTheMeantime() {
        var file = myFixture.addFileToProject("A.java", "class A {}").getVirtualFile();
        var change = new ProjectCopy.Change(file, "A.java", "class Old {}", "class B {}", "B.java");
        assertEquals(1, ProjectCopy.apply(getProject(), List.of(change)).size());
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
