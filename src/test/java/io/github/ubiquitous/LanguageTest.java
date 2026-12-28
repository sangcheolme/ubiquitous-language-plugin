package io.github.ubiquitous;

import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import io.github.ubiquitous.ai.NamingRequest;
import io.github.ubiquitous.exchange.ImportPlan;
import io.github.ubiquitous.exchange.Sheet;
import io.github.ubiquitous.glossary.Glossary;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.replace.TermChange;
import io.github.ubiquitous.settings.AiSettings;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Checks glossaries in other languages than Korean, and the English UI. */
public class LanguageTest extends BasePlatformTestCase {

    private static final String JAPANESE = """
            | 用語 | コード | 説明 | 非推奨 |
            |---|---|---|---|
            | 会員 | Member | 登録した人 | User |
            | 受講申込 | Enrollment | 講座を申し込むこと | |
            """;
    private static final String ENGLISH = """
            | Term | Definition |
            |---|---|
            | Member | Someone who signed up |
            | Sales order | A confirmed purchase |
            """;

    public void testRecognizesHeadersInManyLanguages() {
        assertEquals(List.of("会員", "受講申込"), GlossaryMarkdown.parse(JAPANESE).stream().map(Term::word).toList());
        assertEquals("User", GlossaryMarkdown.parse(JAPANESE).getFirst().get("非推奨"));
        for (String header : List.of("Deutsch | Code", "German | English", "독일어 | 영어", "Begriff | Englisch", "français | code",
                "中文 | 英文", "术语 | 代码", "Name | Code", "Word | English",
                "Concept | Identifier", "이름 | 영문", "단어 | 코드", "Термин | Код", "Название | Английский", "Termo | Código", "Nome | Inglês",
                "Termine | Codice", "Begrip | Engels", "Nazwa | Kod", "용어 | 클래스명",
                "용어 | 변수명", "논리명 | 물리명", "Term | Class name", "국문 | 영문", "항목 | 코드")) {
            assertEquals(header, List.of(GlossaryMarkdown.TERM, GlossaryMarkdown.CODE),
                    GlossaryMarkdown.columnNames(List.of(header.split(" \\| "))));
        }
        assertEquals("用語", GlossaryMarkdown.titles(JAPANESE).get(GlossaryMarkdown.TERM));
        // With several language columns, the first is the term and the others are free columns
        assertEquals(List.of(GlossaryMarkdown.TERM, "日本語", GlossaryMarkdown.CODE),
                GlossaryMarkdown.columnNames(List.of("한국어", "日本語", "영어")));
    }

    public void testRecognizesDescriptionsInMoreLanguages() {
        for (String header : List.of("Термин | Тип | Описание", "Termo | Categoria | Descrição", "Termine | Tipo | Definizione",
                "Name | Type | Meaning")) {
            assertEquals(header, List.of(GlossaryMarkdown.TERM, GlossaryMarkdown.TYPE, GlossaryMarkdown.DESCRIPTION),
                    GlossaryMarkdown.columnNames(List.of(header.split(" \\| "))));
        }
    }

    public void testACommonTitleIsTheTermOnlyWithoutAClearerOne() {
        assertEquals(List.of("Name", GlossaryMarkdown.TERM, GlossaryMarkdown.CODE),
                GlossaryMarkdown.columnNames(List.of("Name", "Term", "Code")));
        assertEquals(List.of(GlossaryMarkdown.CODE, GlossaryMarkdown.TERM), GlossaryMarkdown.columnNames(List.of("코드 이름", "용어")));
        String members = "| Name | Description |\n|---|---|\n| Alice | Backend |\n\n";
        assertEquals(List.of("Member", "Sales order"), GlossaryMarkdown.parse(members + ENGLISH).stream().map(Term::word).toList());
        // With code names it is a glossary, whatever the title of the term is
        String two = "| 용어 | 코드 |\n|---|---|\n| 주문 | Order |\n\n| 이름 | 코드 |\n|---|---|\n| 결제 | Payment |\n";
        assertEquals(List.of("주문", "결제"), GlossaryMarkdown.parse(two).stream().map(Term::word).toList());
        // Other codes are not terms, and new terms go to the table with the clear title
        String codes = "| 이름 | 코드 |\n|---|---|\n| Korea | KR |\n| 재고 없음 | E1001 |\n| 없음 | 404 |\n\n";
        String terms = "| 용어 | 코드 | 설명 |\n|---|---|---|\n| 주문 | Order | 산 것 |\n";
        assertEquals(List.of("주문"), GlossaryMarkdown.parse(codes + terms).stream().map(Term::word).toList());
        Term refund = new Term("환불", "Refund", "돌려줌");
        assertEquals(codes + terms + "| 환불 | Refund | 돌려줌 |\n", GlossaryMarkdown.merge(codes + terms, List.of(), List.of(refund)));
        assertEquals(codes + "X\n| 용어 | 코드 |\n| --- | --- |\n",
                GlossaryMarkdown.replaceTables(codes + terms, "X\n", List.of(List.of("용어", "코드"))));
        // One code name is enough, because a glossary can have many abbreviations
        String short1 = "| 이름 | 코드 |\n|---|---|\n| 결제 | Payment |\n| 재고 단위 | SKU |\n| 부가세 | VAT |\n\n";
        assertEquals(List.of("Payment", "SKU", "VAT", "Order"),
                GlossaryMarkdown.parse(short1 + terms).stream().map(Term::code).toList());
        // Without any other glossary, nothing is left out silently
        String short2 = "| 이름 | 코드 |\n|---|---|\n| 재고 단위 | SKU |\n\n";
        assertEquals(List.of("SKU", "SKU"), GlossaryMarkdown.parse(short2 + short2).stream().map(Term::code).toList());
        // The only table is the glossary, even when its few terms look like other codes
        assertEquals(List.of("SKU"), GlossaryMarkdown.parse("| Name | Code |\n|---|---|\n| Stock unit | SKU |\n").stream()
                .map(Term::code).toList());
        String named = "| 이름 | 코드 |\n|---|---|\n| 결제 | Payment |\n| 상태 | IN_STOCK |\n| 재고 관리 단위 | SKU |\n\n";
        assertEquals(4, GlossaryMarkdown.parse(named + terms).size());
        assertEquals(named + terms + "| 환불 | Refund | 돌려줌 |\n", GlossaryMarkdown.merge(named + terms, List.of(), List.of(refund)));
        // A clearer code name column wins
        assertEquals(List.of("클래스명", GlossaryMarkdown.TERM, GlossaryMarkdown.CODE),
                GlossaryMarkdown.columnNames(List.of("클래스명", "용어", "영문")));
        assertEquals(List.of(GlossaryMarkdown.TYPE, GlossaryMarkdown.TERM), GlossaryMarkdown.columnNames(List.of("Type", "Term")));
        assertEquals(List.of("Alice"), GlossaryMarkdown.parse(members).stream().map(Term::word).toList());
    }

    public void testEnglishTermsNeedNoCodeName() throws Exception {
        assertEquals(List.of("Member", "SalesOrder"), GlossaryMarkdown.parse(ENGLISH).stream().map(Term::code).toList());
        // The code name of a term that is not English is unknown, so this is not a glossary table
        assertEquals(0, GlossaryMarkdown.parse("| 용어 | 설명 |\n|---|---|\n| 회원 | 가입한 사람 |\n").size());

        var file = myFixture.addFileToProject("glossary.md", ENGLISH).getVirtualFile();
        GlossaryService service = GlossaryService.getInstance(getProject());
        service.add(List.of(new Term("Coupon", "", "A discount")));
        assertEquals(ENGLISH + "| Coupon | A discount |\n", VfsUtilCore.loadText(file));
        // The column is added once a code name differs from the generated one
        service.update(service.terms().getLast(), GlossaryMarkdown.CODE, "Voucher");
        assertEquals("""
                | Term | Definition | Code |
                | --- | --- | --- |
                | Member | Someone who signed up |  |
                | Sales order | A confirmed purchase |  |
                | Coupon | A discount | Voucher |
                """, VfsUtilCore.loadText(file));
        assertEquals(List.of("Member", "SalesOrder", "Voucher"), service.terms().stream().map(Term::code).toList());
    }

    public void testNewEnglishGlossaryGetsACodeColumnOnlyWhenNeeded() throws Exception {
        AiSettings.getInstance().getState().language = "en";
        try {
            GlossaryService service = GlossaryService.getInstance(getProject());
            service.add(List.of(new Term("Sales order", "", "A confirmed purchase")));
            assertEquals("glossary.md", service.findFile().getName());
            String text = VfsUtilCore.loadText(service.findFile());
            assertTrue(text, text.endsWith("| Type | Term | Description |\n|---|---|---|\n|  | Sales order | A confirmed purchase |\n"));
            // After all terms are deleted, new ones go into the same table
            service.delete(service.terms());
            service.add(List.of(new Term("Customer", "Party", "")));
            text = VfsUtilCore.loadText(service.findFile());
            assertTrue(text, text.endsWith("| Type | Term | Description | Code |\n| --- | --- | --- | --- |\n|  | Customer |  | Party |\n"));
        } finally {
            AiSettings.getInstance().getState().language = "ko";
        }
    }

    public void testFindsTermsInLanguagesWithoutSpaces() {
        List<Term> terms = new ArrayList<>(GlossaryMarkdown.parse(JAPANESE));
        for (int i = 0; i < 300; i++) terms.add(new Term("項目" + (char) ('一' + i * 7), "Item" + (char) ('A' + i % 26) + "x", ""));
        terms.add(new Term("Bestellübersicht", "OrderSummary", ""));
        Glossary glossary = new Glossary(terms);
        assertEquals("Enrollment", glossary.search(request("// 会員が受講申込をする"), 5).getFirst().code());
        assertEquals("OrderSummary", glossary.search(request("// zeigt die Bestellübersicht an"), 5).getFirst().code());
        assertEquals(List.of("OrderSummaryService"), glossary.names().suggest("BestellübersichtService"));
    }

    private static NamingRequest request(String code) {
        return new NamingRequest("method", "", "", "Java", "A.java", code, code);
    }

    public void testMentionsTheOtherSpellingOnlyWhenThereIsOne() {
        Term korean = new Term("거래처", "Vendor", "");
        assertEquals(new TermChange("Vendor", "Party", "거래처"),
                TermChange.of(korean, GlossaryMarkdown.CODE, "Party", new Term("거래처", "Party", "")));
        Term english = new Term("Sales order", "", "");
        assertEquals(new TermChange("Sales order", "Purchase", ""),
                TermChange.of(english, GlossaryMarkdown.TERM, "Purchase", new Term("Purchase", "", "")));
        assertEquals(new TermChange("SalesOrder", "Purchase", ""),
                TermChange.of(english, GlossaryMarkdown.CODE, "Purchase", new Term("Sales order", "Purchase", "")));
        assertTrue(new TermChange("会員", "利用者", "Member").pattern().matcher("// 新会員を登録").find());
        Pattern german = new TermChange("Übung", "Aufgabe", "").pattern();
        assertTrue(german.matcher("neueÜbung").find() && german.matcher("übung").find());
        assertFalse(german.matcher("Prüfübung").find());
    }

    public void testImportsAnEnglishFile() {
        Sheet sheet = new Sheet("a", List.of(List.of("Term", "Definition"), List.of("Sales order", "New"), List.of("Gift card", ""),
                List.of("쿠폰", "")));
        assertTrue(sheet.hasGlossary());
        ImportPlan plan = ImportPlan.of(GlossaryMarkdown.parse(ENGLISH), sheet,
                List.of(GlossaryMarkdown.TERM, GlossaryMarkdown.DESCRIPTION), true);
        assertEquals(List.of(ImportPlan.Status.CHANGE, ImportPlan.Status.ADD, ImportPlan.Status.SKIP),
                plan.rows().stream().map(ImportPlan.Row::status).toList());
        assertEquals("GiftCard", plan.newTerms().getFirst().code());
    }

    public void testCreatesAnEnglishGlossaryInTheEnglishUi() throws Exception {
        AiSettings.getInstance().getState().language = "en";
        GlossaryService service = GlossaryService.getInstance(getProject());
        assertEquals("Term", service.title(GlossaryMarkdown.TERM));
        service.add(List.of(new Term("Member", "", "Someone")));
        assertEquals("glossary.md", service.findFile().getName());
        assertEquals("# Glossary\n\n| Type | Term | Description |\n|---|---|---|\n|  | Member | Someone |\n",
                VfsUtilCore.loadText(service.findFile()));
        assertEquals("Add", ImportPlan.Status.ADD.toString());
    }

    public void testDatesFollowTheUiLanguage() {
        var date = java.util.Date.from(java.time.LocalDateTime.of(2026, 12, 28, 14, 49).atZone(java.time.ZoneId.systemDefault())
                .toInstant());
        AiSettings.getInstance().getState().language = "en";
        // The space before PM depends on the Java version
        assertEquals("Dec 28, 2026, 2:49 PM", Texts.dateTime(date).replace('\u202f', ' '));
        assertEquals("Dec 28, 2026", Texts.date(date));
        AiSettings.getInstance().getState().language = "ko";
        assertEquals("2026. 12. 28. 오후 2:49", Texts.dateTime(date));
        assertEquals("2026. 12. 28.", Texts.date(date));
    }

    /** Every language must have the same keys and placeholders, and every key used in the code must exist. */
    public void testNoTextIsMissing() throws Exception {
        var english = Texts.bundle("en");
        var korean = Texts.bundle("ko");
        assertEquals(new TreeSet<>(english.keySet()), new TreeSet<>(korean.keySet()));
        for (String key : english.keySet()) {
            assertEquals(key, slots(english.getString(key)), slots(korean.getString(key)));
            // MessageFormat is not used, so a doubled quote would show up as two
            for (var bundle : List.of(english, korean)) assertFalse(key, bundle.getString(key).contains("''"));
            if (!key.startsWith("guide.text")) assertFalse(key, english.getString(key).matches("(?s).*[가-힣].*"));
        }
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file);
                // In a Turkish locale I becomes ı, and keys of texts are not found
                assertFalse(file.toString(), Pattern.compile("(to(Lower|Upper)Case\\(\\)|String::to(Lower|Upper)Case)").matcher(source)
                        .find());
                Pattern.compile("Texts\\.get\\(\"([a-zA-Z.]+)\"").matcher(source).results()
                        .filter(match -> !match.group(1).endsWith("."))
                        .forEach(match -> assertTrue(file + ": " + match.group(1), english.containsKey(match.group(1))));
                // UI text written directly in the code is not translated. Only the lists that recognize glossary
                // headers and file names, and the language names in the settings, are exceptions
                if (Set.of("GlossaryMarkdown.java", "GlossaryService.java", "AiConfigurable.java", "ClaudeStandby.java")
                        .contains(file.getFileName().toString())) continue;
                source.lines().filter(line -> !line.strip().matches("(?s)(//|\\*|/\\*).*"))
                        .forEach(line -> assertFalse(file + ": " + line, line.replaceAll("//.*", "").matches(".*\"[^\"]*[가-힣].*")));
            }
        }
    }

    private static Set<String> slots(String text) {
        Set<String> slots = new TreeSet<>();
        Pattern.compile("\\{\\d}").matcher(text).results().forEach(match -> slots.add(match.group()));
        return slots;
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            AiSettings.getInstance().loadState(new AiSettings.Data());
        } finally {
            super.tearDown();
        }
    }
}
