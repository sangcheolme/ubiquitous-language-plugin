package io.github.ubiquitous.exchange;

import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import io.github.ubiquitous.exchange.ImportPlan.Status;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class ImportPlanTest extends BasePlatformTestCase {

    private static final String GLOSSARY = """
            | 한국어 | 영어 | 설명 |
            |---|---|---|
            | 회원 | `Member` | 가입한 사람 |
            | 협력사 | Vendor | 회사 |

            | 용어 | 코드 |
            |---|---|
            | 강의 | Course |
            | 주문 | Order |
            | 주문 | Request |
            """;
    private static final Sheet SHEET = new Sheet("용어", List.of(
            List.of("우리 팀 용어집"), List.of("용어", "영문", "담당", "정의"),
            List.of("회원", "member", "", "가입한  사람"), List.of("협력사", "Party", "제휴팀", ""),
            List.of("강의", "Course", "콘텐츠팀"), List.of("쿠폰", "Coupon", "마케팅", "할인권"),
            List.of("쿠폰", "Coupon"), List.of("이름 없음", ""), List.of("주문", "PurchaseOrder"), List.of()));
    private static final List<String> MAPPING = List.of(GlossaryMarkdown.TERM, GlossaryMarkdown.CODE, "담당", GlossaryMarkdown.DESCRIPTION);

    private static List<Status> statuses(ImportPlan plan) {
        return plan.rows().stream().map(ImportPlan.Row::status).toList();
    }

    public void testDecidesWhatToDoWithEachRow() {
        List<Term> terms = GlossaryMarkdown.parse(GLOSSARY);
        assertEquals(1, SHEET.header());
        ImportPlan keep = ImportPlan.of(terms, SHEET, MAPPING, false);
        // A difference only in the case of English letters counts as a change
        assertEquals(List.of(Status.KEEP, Status.KEEP, Status.KEEP, Status.ADD, Status.SKIP, Status.SKIP, Status.SKIP), statuses(keep));
        assertTrue(keep.changes().isEmpty());
        ImportPlan overwrite = ImportPlan.of(terms, SHEET, MAPPING, true);
        assertEquals(3, overwrite.count(Status.CHANGE));
        assertEquals(Map.of(GlossaryMarkdown.CODE, "Party", "담당", "제휴팀"), overwrite.rows().get(1).changes());
        assertEquals(List.of(3, 4, 5, 6, 7, 8, 9), overwrite.rows().stream().map(ImportPlan.Row::number).toList());
    }

    public void testImportingAgainChangesNothing() throws Exception {
        var file = myFixture.addFileToProject("glossary.md", GLOSSARY).getVirtualFile();
        GlossaryService service = GlossaryService.getInstance(getProject());
        ImportPlan plan = ImportPlan.of(service.terms(), SHEET, MAPPING, true);
        service.merge(plan.changes(), plan.newTerms());
        assertEquals("""
                | 한국어 | 영어 | 설명 | 담당 |
                | --- | --- | --- | --- |
                | 회원 | `member` | 가입한 사람 |  |
                | 협력사 | Party | 회사 | 제휴팀 |
                | 쿠폰 | `Coupon` | 할인권 | 마케팅 |

                | 용어 | 코드 | 담당 |
                | --- | --- | --- |
                | 강의 | Course | 콘텐츠팀 |
                | 주문 | Order |  |
                | 주문 | Request |  |
                """, com.intellij.openapi.vfs.VfsUtilCore.loadText(file));
        ImportPlan again = ImportPlan.of(service.terms(), SHEET, MAPPING, true);
        assertEquals(0, again.count(Status.ADD) + again.count(Status.CHANGE));
        // Edits nothing if the file changed after the preview
        assertThrows(java.io.IOException.class, () -> service.merge(plan.changes(), plan.newTerms()));
    }

    public void testImportsWithoutAGlossary() throws Exception {
        GlossaryService service = GlossaryService.getInstance(getProject());
        ImportPlan plan = ImportPlan.of(service.terms(), SHEET, MAPPING, false);
        service.merge(plan.changes(), plan.newTerms());
        assertEquals(List.of("회원", "협력사", "강의", "쿠폰", "주문"), service.terms().stream().map(Term::word).toList());
        assertEquals("제휴팀", service.terms().get(1).get("담당"));
    }

    public void testImportsTenThousandTermsQuickly() throws Exception {
        List<List<String>> rows = new ArrayList<>(List.of(List.of("한국어", "영어", "메모")));
        for (int i = 0; i < 10_000; i++) rows.add(List.of("용어" + i, "Term" + i, "메모" + i));
        myFixture.addFileToProject("glossary.md", "| 한국어 | 영어 | 메모 |\n|---|---|---|\n");
        GlossaryService service = GlossaryService.getInstance(getProject());
        List<String> mapping = List.of(GlossaryMarkdown.TERM, GlossaryMarkdown.CODE, "메모");
        service.merge(Map.of(), ImportPlan.of(service.terms(), new Sheet("a", rows), mapping, true).newTerms());
        for (int i = 1; i < rows.size(); i++) rows.set(i, List.of("용어" + (i - 1), "Term" + (i - 1), "바뀜" + i));
        long start = System.nanoTime();
        ImportPlan plan = ImportPlan.of(service.terms(), new Sheet("a", rows), mapping, true);
        assertEquals(10_000, plan.count(Status.CHANGE));
        service.merge(plan.changes(), plan.newTerms());
        long ms = (System.nanoTime() - start) / 1_000_000;
        System.out.println("IMPORT " + ms + "ms");
        assertEquals("바뀜10000", service.terms().getLast().get("메모"));
        assertTrue(ms + "ms", ms < 5_000);
    }
}
