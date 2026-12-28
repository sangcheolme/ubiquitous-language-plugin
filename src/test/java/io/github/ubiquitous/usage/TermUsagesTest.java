package io.github.ubiquitous.usage;

import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import io.github.ubiquitous.glossary.Glossary;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.NameTerms;
import io.github.ubiquitous.glossary.Term;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public class TermUsagesTest extends BasePlatformTestCase {

    private static final String GLOSSARY = """
            | 분류 | 한국어 | 영어 | 설명 | 축약어 |
            |---|---|---|---|---|
            | 엔티티 | 주문 | Order | 고객이 <b>산</b> 것 | |
            | 엔티티 | 주문 상품 | OrderProduct | 주문에 담긴 상품 | |
            | 엔티티 | 반 | Class | 수업을 듣는 묶음 | |
            | 상태 | 재직 | ACTIVE | | |
            | 엔티티 | 부가 가치세 | ValueAddedTax | | vat |
            | 엔티티 | 쿠폰 | Coupon | 할인 | |
            | 동사 | 조회 | find | 없을 수 있다 | |
            """;
    private static final String CODE = """
            /** Coupon은 아직 없다. */
            public class OrderService {
                enum Status { ACTIVE }
                record Line(OrderProduct orderProducts) { }
                private int vatRate; // Coupon
                OrderService(int order) { }
                int findOrders(int orderId) { int order = orderId; return order; }
                String text() { return "http://a"; }
            }
            class OrderProduct { }
            """;

    private NameTerms names() {
        return GlossaryService.getInstance(getProject()).glossary().inNames();
    }

    private List<String> in(String name) {
        return names().in(name).stream().map(Term::word).toList();
    }

    public void testFindsTermsInsideNames() {
        myFixture.addFileToProject("glossary.md", GLOSSARY);
        assertEquals(List.of("주문"), in("OrderService"));
        assertEquals(List.of("조회", "주문"), in("findOrders"));
        assertEquals(List.of("주문 상품"), in("ORDER_PRODUCT_ID"));
        assertEquals(List.of("주문 상품", "쿠폰"), in("order_products_coupon"));
        assertEquals(List.of("부가 가치세"), in("vatRate"));
        assertEquals(List.of("주문 상품"), in("주문상품"));
        assertEquals(List.of(), in("border"));
        // Verbs are found only as the first word of a method
        assertEquals(List.of(), in("FindBar"));
        assertEquals(List.of(), in("canFind"));
        assertEquals(List.of(), new Glossary(List.of()).inNames().in("order"));
    }

    private List<String> declarations(String word) {
        List<Term> terms = GlossaryService.getInstance(getProject()).terms().stream().filter(term -> term.word().equals(word)).toList();
        return background(() -> TermUsages.find(getProject(), terms)).stream().map(usage ->
                usage.getRangeInElement().substring(usage.getElement().getText())).toList();
    }

    private <T> T background(java.util.concurrent.Callable<T> work) {
        return PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread(work), 20_000);
    }

    public void testFindsOnlyDeclarationsUsingATerm() {
        myFixture.addFileToProject("glossary.md", GLOSSARY);
        myFixture.addFileToProject("OrderService.java", CODE);
        // Leaves out parameters, local variables and constructors, and includes record fields
        assertEquals(List.of("OrderService", "findOrders"), declarations("주문"));
        assertEquals(List.of("orderProducts", "OrderProduct"), declarations("주문 상품"));
        assertEquals(List.of("ACTIVE"), declarations("재직"));
        assertEquals(List.of("vatRate"), declarations("부가 가치세"));
        assertEquals(List.of("findOrders"), declarations("조회"));
        assertEquals(List.of(), declarations("쿠폰"));
    }

    public void testFindsTermsMissingFromTheCode() {
        myFixture.addFileToProject("glossary.md", GLOSSARY);
        myFixture.addFileToProject("OrderService.java", CODE);
        // What remains is 쿠폰 (coupon), found only in comments, and 반 (class), found only as the keyword class
        assertEquals(List.of("반", "쿠폰"), background(() -> TermUsages.unused(getProject())).stream().map(Term::word).toList());
        assertEquals("a \"http://b\"  \n c", TermUsages.withoutComments("a \"http://b\" // x\n c", "java"));
        assertEquals("a // b  \n", TermUsages.withoutComments("a // b # x\n", "py"));
        assertEquals("select '--'  \n b", TermUsages.withoutComments("select '--' -- x\n b", "SQL"));
        assertEquals("#[A]  \n ", TermUsages.withoutComments("#[A] # x\n// y", "php"));
    }

    public void testReadsLanguagesTheIdeCannotParse() {
        myFixture.addFileToProject("glossary.md", GLOSSARY);
        // Does not call every term unused when there is no code to read
        assertNull(background(() -> TermUsages.unused(getProject())));
        myFixture.addFileToProject("order.cpp", "#include <a>\n// Coupon\nclass OrderProduct { int vatRate; };\nOrderProduct* findOrders();\n");
        assertEquals(List.of("반", "재직", "쿠폰"), background(() -> TermUsages.unused(getProject())).stream().map(Term::word).toList());
        assertEquals(List.of("OrderProduct"), declarations("주문 상품"));
        assertEquals(List.of("findOrders"), declarations("주문"));
        assertEquals(List.of(), declarations("쿠폰"));
        for (String name : List.of("a.mjs", "a.cts", "a.m", "a.lua", "a.ex", "a.H")) {
            myFixture.addFileToProject(name, "Coupon = 1");
            assertEquals(name, List.of("반", "재직"), background(() -> TermUsages.unused(getProject())).stream().map(Term::word).toList());
            deleteFile(name);
        }
        assertEquals("a // b  \n", TermUsages.withoutComments("a // b -- x\n", "lua"));
        assertEquals("it's  \n", TermUsages.withoutComments("it's ; x\n", "clj"));
    }

    private void deleteFile(String name) {
        try {
            com.intellij.openapi.application.WriteAction.run(() -> myFixture.findFileInTempDir(name).delete(this));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private Map<String, String> tooltips() {
        Map<String, String> found = new TreeMap<>();
        for (HighlightInfo info : myFixture.doHighlighting(HighlightSeverity.INFORMATION)) {
            if (info.getToolTip() != null && info.getToolTip().contains("</b> = ")) found.put(info.getText(), info.getToolTip());
        }
        return found;
    }

    public void testAddsMeaningsToNames() throws Exception {
        var glossary = myFixture.addFileToProject("glossary.md", GLOSSARY).getVirtualFile();
        myFixture.configureByText("OrderService.java", CODE);
        Map<String, String> tooltips = tooltips();
        assertEquals("<html><div><b>주문</b> = Order · 엔티티<br>고객이 &lt;b&gt;산&lt;/b&gt; 것</div></html>", tooltips.get("OrderService"));
        assertTrue(tooltips.get("findOrders"), tooltips.get("findOrders").contains("조회</b> = find · 동사<br>없을 수 있다</div><div style='margin-top:8'><b>주문"));
        assertFalse(tooltips.toString(), tooltips.containsKey("class") || tooltips.containsKey("Coupon") || tooltips.containsKey("text"));
        com.intellij.openapi.application.WriteAction.run(() ->
                glossary.setBinaryContent(GLOSSARY.replace("| 주문 |", "| 오더 |").getBytes(glossary.getCharset())));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertTrue(tooltips().get("OrderService").contains("오더"));
        // Not added to prose
        myFixture.configureByText("a.txt", "Order");
        assertTrue(tooltips().isEmpty());
    }

    /** The editor must not slow down even with a large glossary. */
    public void testFindsNamesQuicklyWithTenThousandTerms() {
        List<Term> terms = new java.util.ArrayList<>();
        for (int i = 0; i < 10_000; i++) terms.add(new Term("용어" + i, "Order" + (char) ('A' + i % 26) + "x" + (char) ('A' + i / 26 % 26)
                + "y" + (char) ('A' + i / 676) + "z", ""));
        NameTerms names = new Glossary(terms).inNames();
        long start = System.nanoTime();
        for (int i = 0; i < 2_000; i++) names.in("findOrderAxByCz" + i);
        long millis = (System.nanoTime() - start) / 1_000_000;
        System.out.println("NAMES-10K " + millis + "ms");
        assertTrue(millis + "ms", millis < 5_000);
    }
}
