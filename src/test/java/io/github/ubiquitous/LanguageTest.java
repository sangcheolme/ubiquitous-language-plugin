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

/** 한국어가 아닌 용어 사전과 영어 화면을 확인한다. */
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

    public void test여러_언어의_머리글을_알아본다() {
        assertEquals(List.of("会員", "受講申込"), GlossaryMarkdown.parse(JAPANESE).stream().map(Term::word).toList());
        assertEquals("User", GlossaryMarkdown.parse(JAPANESE).getFirst().get("非推奨"));
        for (String header : List.of("Deutsch | Code", "German | English", "독일어 | 영어", "Begriff | Englisch", "français | code", "中文 | 英文", "术语 | 代码")) {
            assertEquals(header, List.of(GlossaryMarkdown.TERM, GlossaryMarkdown.CODE),
                    GlossaryMarkdown.columnNames(List.of(header.split(" \\| "))));
        }
        assertEquals("用語", GlossaryMarkdown.titles(JAPANESE).get(GlossaryMarkdown.TERM));
        // 언어 열이 여러 개면 첫 열이 용어이고 나머지는 자유로운 열이다
        assertEquals(List.of(GlossaryMarkdown.TERM, "日本語", GlossaryMarkdown.CODE),
                GlossaryMarkdown.columnNames(List.of("한국어", "日本語", "영어")));
    }

    public void test영어_용어는_코드_이름이_없어도_된다() throws Exception {
        assertEquals(List.of("Member", "SalesOrder"), GlossaryMarkdown.parse(ENGLISH).stream().map(Term::code).toList());
        // 영어가 아닌 용어가 있으면 코드 이름을 알 수 없으므로 용어 표로 보지 않는다
        assertEquals(0, GlossaryMarkdown.parse("| 용어 | 설명 |\n|---|---|\n| 회원 | 가입한 사람 |\n").size());

        var file = myFixture.addFileToProject("glossary.md", ENGLISH).getVirtualFile();
        GlossaryService service = GlossaryService.getInstance(getProject());
        service.add(List.of(new Term("Coupon", "", "A discount")));
        assertEquals(ENGLISH + "| Coupon | A discount |\n", VfsUtilCore.loadText(file));
        // 만든 이름과 다른 코드 이름을 적으면 그때 열을 더한다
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

    public void test영어_화면의_새_사전에는_필요할_때만_코드_열이_생긴다() throws Exception {
        AiSettings.getInstance().getState().language = "en";
        try {
            GlossaryService service = GlossaryService.getInstance(getProject());
            service.add(List.of(new Term("Sales order", "", "A confirmed purchase")));
            assertEquals("glossary.md", service.findFile().getName());
            String text = VfsUtilCore.loadText(service.findFile());
            assertTrue(text, text.endsWith("| Type | Term | Description |\n|---|---|---|\n|  | Sales order | A confirmed purchase |\n"));
            // 용어를 모두 지워도 같은 표에 이어서 적는다
            service.delete(service.terms());
            service.add(List.of(new Term("Customer", "Party", "")));
            text = VfsUtilCore.loadText(service.findFile());
            assertTrue(text, text.endsWith("| Type | Term | Description | Code |\n| --- | --- | --- | --- |\n|  | Customer |  | Party |\n"));
        } finally {
            AiSettings.getInstance().getState().language = "ko";
        }
    }

    public void test띄어_쓰지_않는_언어의_용어를_찾는다() {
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

    public void test남겨_둘_표기가_있을_때만_알린다() {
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

    public void test영어_파일을_가져온다() {
        Sheet sheet = new Sheet("a", List.of(List.of("Term", "Definition"), List.of("Sales order", "New"), List.of("Gift card", ""), List.of("쿠폰", "")));
        assertTrue(sheet.hasGlossary());
        ImportPlan plan = ImportPlan.of(GlossaryMarkdown.parse(ENGLISH), sheet, List.of(GlossaryMarkdown.TERM, GlossaryMarkdown.DESCRIPTION), true);
        assertEquals(List.of(ImportPlan.Status.CHANGE, ImportPlan.Status.ADD, ImportPlan.Status.SKIP),
                plan.rows().stream().map(ImportPlan.Row::status).toList());
        assertEquals("GiftCard", plan.newTerms().getFirst().code());
    }

    public void test영어_화면에서는_영어_사전을_만든다() throws Exception {
        AiSettings.getInstance().getState().language = "en";
        GlossaryService service = GlossaryService.getInstance(getProject());
        assertEquals("Term", service.title(GlossaryMarkdown.TERM));
        service.add(List.of(new Term("Member", "", "Someone")));
        assertEquals("glossary.md", service.findFile().getName());
        assertEquals("# Glossary\n\n| Type | Term | Description |\n|---|---|---|\n|  | Member | Someone |\n",
                VfsUtilCore.loadText(service.findFile()));
        assertEquals("Add", ImportPlan.Status.ADD.toString());
    }

    public void test날짜도_화면_언어를_따른다() {
        var date = java.util.Date.from(java.time.LocalDateTime.of(2026, 12, 28, 14, 49).atZone(java.time.ZoneId.systemDefault()).toInstant());
        AiSettings.getInstance().getState().language = "en";
        // Java의 버전에 따라 PM 앞의 공백이 다르다
        assertEquals("Dec 28, 2026, 2:49 PM", Texts.dateTime(date).replace('\u202f', ' '));
        assertEquals("Dec 28, 2026", Texts.date(date));
        AiSettings.getInstance().getState().language = "ko";
        assertEquals("2026. 12. 28. 오후 2:49", Texts.dateTime(date));
        assertEquals("2026. 12. 28.", Texts.date(date));
    }

    /** 언어마다 키와 넣을 값의 자리가 같고, 코드에서 쓰는 키가 모두 있어야 한다. */
    public void test빠진_문구가_없다() throws Exception {
        var english = Texts.bundle("en");
        var korean = Texts.bundle("ko");
        assertEquals(new TreeSet<>(english.keySet()), new TreeSet<>(korean.keySet()));
        for (String key : english.keySet()) {
            assertEquals(key, slots(english.getString(key)), slots(korean.getString(key)));
            // MessageFormat을 쓰지 않으므로 따옴표를 겹쳐 적으면 화면에 두 개가 나온다
            for (var bundle : List.of(english, korean)) assertFalse(key, bundle.getString(key).contains("''"));
            if (!key.startsWith("guide.text")) assertFalse(key, english.getString(key).matches("(?s).*[가-힣].*"));
        }
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file);
                // 터키어 환경에서는 I가 ı로 바뀌어 문구의 키를 찾지 못한다
                assertFalse(file.toString(), Pattern.compile("(to(Lower|Upper)Case\\(\\)|String::to(Lower|Upper)Case)").matcher(source).find());
                Pattern.compile("Texts\\.get\\(\"([a-zA-Z.]+)\"").matcher(source).results()
                        .filter(match -> !match.group(1).endsWith("."))
                        .forEach(match -> assertTrue(file + ": " + match.group(1), english.containsKey(match.group(1))));
                // 화면 문구를 코드에 직접 적으면 번역되지 않는다. 사전 머리글과 파일 이름을 찾는 목록, 설정의 언어 이름만 예외다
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
