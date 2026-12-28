package io.github.ubiquitous;

import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.Term;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GlossaryMarkdownTest {

    private static final String SIMPLE = """
            # 용어 사전

            | **한국어** | **영어** | **설명** |
            | --- | --- | --- |
            | 회원 | Member | 강의를 수강하는 사용자 |

            끝
            """;
    private static final String DETAILED = """
            ## 1. 핵심

            | 기준 용어 | 코드/영문 | 의미 | 비권장/혼용 표현 |
            |---|---|---|---|
            | 협력사 | `Party` | 외부 회사 | 거래처, 고객사 |

            | 항목 | 값 |
            |---|---|
            | 무시 | 됨 |

            | 코드 값 | 화면/한글 |
            |---|---|
            | `ACTIVE` | 재직 |
            """;

    @Test
    public void readsBoldHeaders() {
        assertEquals(List.of(new Term("회원", "Member", "강의를 수강하는 사용자", 4)), GlossaryMarkdown.parse(SIMPLE));
    }

    @Test
    public void readsOnlyGlossaryTablesAmongSeveral() {
        assertEquals(List.of(new Term("협력사", "Party", "외부 회사", 4, java.util.Map.of("비권장/혼용 표현", "거래처, 고객사")),
                new Term("재직", "ACTIVE", "", 12)), GlossaryMarkdown.parse(DETAILED));
    }

    @Test
    public void appendsInTheFormatOfTheFirstGlossaryTable() {
        String result = GlossaryMarkdown.append(DETAILED, List.of(new Term("견적", "Quotation", "A|B\n금액")));
        assertTrue(result, result.contains("| 거래처, 고객사 |\n| 견적 | `Quotation` | A\\|B<br>금액 |  |\n\n| 항목"));
        assertEquals("A|B\n금액", GlossaryMarkdown.parse(result).get(1).description());
        assertEquals(DETAILED, result.replace("| 견적 | `Quotation` | A\\|B<br>금액 |  |\n", ""));
    }

    @Test
    public void createsATableWhenThereIsNone() {
        String result = GlossaryMarkdown.append("# 용어 사전\n", List.of(new Term("강의", "Course", "교육과정")));
        assertEquals("# 용어 사전\n\n| 분류 | 명칭 | 영문명 | 설명 |\n|---|---|---|---|\n|  | 강의 | Course | 교육과정 |\n", result);
    }

    private static final String FREE = """
            | 담당 | 용어 | 코드 | 메모 |
            |:--|---|---|---|
            | 정산팀 | 거래처 | **`Vendor`** | a\\|b |
            | 회원팀 | 회원 | `Member` |

            중간 글

            | 한국어 | 영어 |
            |---|---|
            | 강의 | Course |
            """;

    @Test
    public void readsExtraColumnsAndWritesThemForNewTerms() {
        Term vendor = GlossaryMarkdown.parse(FREE).getFirst();
        assertEquals(java.util.Map.of("담당", "정산팀", "메모", "a|b"), vendor.extras());
        assertEquals(List.of(GlossaryMarkdown.TERM, GlossaryMarkdown.CODE, GlossaryMarkdown.DESCRIPTION, "담당", "메모"),
                GlossaryMarkdown.columns(FREE));
        assertEquals(List.of("담당", GlossaryMarkdown.TERM, GlossaryMarkdown.CODE, "메모"), GlossaryMarkdown.newTermColumns(FREE));
        String added = GlossaryMarkdown.append(FREE, List.of(new Term("쿠폰", "Coupon", "", -1, java.util.Map.of("담당", "마케팅"))));
        assertTrue(added, added.contains("| 회원팀 | 회원 | `Member` |\n| 마케팅 | 쿠폰 | Coupon |  |\n"));
    }

    @Test
    public void editsOneCellAndKeepsFormattingAndOtherLines() {
        String english = GlossaryMarkdown.update(FREE, 2, GlossaryMarkdown.CODE, "Party");
        assertEquals(FREE.replace("Vendor", "Party"), english);
        assertTrue(GlossaryMarkdown.update(FREE, 3, "메모", "x|y").contains("| 회원팀 | 회원 | `Member` | x\\|y |\n"));
        org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> GlossaryMarkdown.update(FREE, 9, "메모", "x"));
        org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> GlossaryMarkdown.update(FREE, 0, GlossaryMarkdown.CODE, "x"));
    }

    @Test
    public void deletesOnlySelectedRows() {
        assertEquals(List.of("회원"), GlossaryMarkdown.parse(GlossaryMarkdown.delete(FREE, List.of(2, 9)))
                .stream().map(Term::word).toList());
    }

    @Test
    public void addsAColumnToEveryGlossaryTable() {
        String result = GlossaryMarkdown.addColumn(FREE, "예시");
        assertTrue(result, result.contains("| 담당 | 용어 | 코드 | 메모 | 예시 |\n| :-- | --- | --- | --- | --- |\n"));
        assertTrue(result, result.contains("| 한국어 | 영어 | 예시 |\n| --- | --- | --- |\n| 강의 | Course |  |\n"));
        assertEquals(result, GlossaryMarkdown.addColumn(result, "예시"));
        assertEquals(3, GlossaryMarkdown.parse(result).size());
        assertEquals("새 뜻", GlossaryMarkdown.parse(GlossaryMarkdown.update(
                GlossaryMarkdown.addColumn(FREE, "의미"), 9, GlossaryMarkdown.DESCRIPTION, "새 뜻")).getLast().description());
    }

    @Test
    public void doesNotReadTablesInCodeBlocksAsTerms() {
        String table = "| 한국어 | 영어 |\n|---|---|\n| %s | %s |\n";
        for (String mark : List.of("```", "~~~~")) {
            String text = mark + "md\n" + table.formatted("예", "Sample") + mark + "\n\n" + table.formatted("회원", "Member");
            assertEquals(List.of("Member"), GlossaryMarkdown.parse(text).stream().map(Term::code).toList());
        }
    }

    @Test
    public void keepsDiscouragedColumnsAsOrdinaryColumns() {
        String text = "| 비권장 용어 | 용어 | 코드 | Avoid codes |\n|---|---|---|---|\n| 거래처 | 협력사 | Party | Vendor |\n";
        Term term = GlossaryMarkdown.parse(text).getFirst();
        assertEquals(new Term("협력사", "Party", "", 2, java.util.Map.of("비권장 용어", "거래처", "Avoid codes", "Vendor")), term);
        assertEquals("- 협력사 = Party", term.toLine());
        assertTrue(GlossaryMarkdown.append(text, List.of(new Term("회원", "Member", ""))).startsWith(text));
    }

    @Test
    public void readsTypeAndAbbreviationForTheAi() {
        String text = "| 분류 | 명칭 | 전체 영문명 | 축약어 | 설명 | 관련 시스템 요소 |\n|---|---|---|---|---|---|\n"
                + "| 속성 | 수량 | `quantity` | `qty` | 상품의 개수 | `order` 테이블 |\n| 엔티티 | 회원 | `member` | | | |\n";
        List<Term> terms = GlossaryMarkdown.parse(text);
        assertEquals("- 수량 = quantity (abbreviation: qty) [속성] : 상품의 개수", terms.getFirst().toLine());
        assertEquals("- 회원 = member [엔티티]", terms.getLast().toLine());
        assertEquals("전체 영문명", GlossaryMarkdown.titles(text).get(GlossaryMarkdown.CODE));
        assertEquals(List.of(GlossaryMarkdown.TYPE, GlossaryMarkdown.ABBREVIATION, GlossaryMarkdown.CODE, GlossaryMarkdown.TERM),
                GlossaryMarkdown.columnNames(List.of("용어 분류", "영문 축약어", "코드", "명칭")));
        assertEquals(List.of(GlossaryMarkdown.TYPE, GlossaryMarkdown.TERM, GlossaryMarkdown.ABBREVIATION, GlossaryMarkdown.DESCRIPTION),
                GlossaryMarkdown.columnNames(List.of("Type", "Term", "Abbreviation", "Description")));
        // When the user adds a type column, the file keeps the title as typed
        assertTrue(GlossaryMarkdown.addColumn("| 명칭 | 영문명 |\n|---|---|\n| 회원 | Member |\n", "분류").startsWith("| 명칭 | 영문명 | 분류 |\n"));
    }

    private static final String CODELESS = "| Term | Description |\n|---|---|\n| Refund | money back |\n| Sales order | a purchase |\n";

    @Test
    public void writesDownTheCodeNameWhenATermStopsBeingEnglish() {
        for (String word : List.of("환불", "Refund/Return", "3D Model")) {
            String result = GlossaryMarkdown.merge(CODELESS, List.of(new GlossaryMarkdown.Edit(2, GlossaryMarkdown.TERM, word)), List.of());
            assertEquals(List.of("Refund", "SalesOrder"), GlossaryMarkdown.parse(result).stream().map(Term::code).toList());
            assertEquals(word, GlossaryMarkdown.parse(result).getFirst().word());
        }
        String renamed = GlossaryMarkdown.merge(CODELESS, List.of(new GlossaryMarkdown.Edit(2, GlossaryMarkdown.TERM, "Payback")),
                List.of());
        assertEquals(CODELESS.replace("Refund", "Payback"), renamed);
        String both = GlossaryMarkdown.merge(CODELESS, List.of(new GlossaryMarkdown.Edit(2, GlossaryMarkdown.TERM, "환불"),
                new GlossaryMarkdown.Edit(2, GlossaryMarkdown.CODE, "Payback")), List.of());
        assertEquals("Payback", GlossaryMarkdown.parse(both).getFirst().code());
    }

    @Test
    public void countsOnlyUnreadableRows() {
        String text = CODELESS + "| 쿠폰 | a discount |\n|  |  |\n";
        assertEquals(List.of("Refund", "Sales order"), GlossaryMarkdown.parse(text).stream().map(Term::word).toList());
        assertEquals(1, GlossaryMarkdown.unread(text));
        assertEquals(0, GlossaryMarkdown.unread(CODELESS));
    }

    @Test
    public void keepsMultilineDescriptions() {
        String text = "| 한국어 | 영어 | 설명 |\n|---|---|---|\n| 회원 | Member | 첫 줄<br/>둘째 줄 |\n";
        Term term = GlossaryMarkdown.parse(text).getFirst();
        assertEquals("첫 줄\n둘째 줄", term.description());
        assertEquals("- 회원 = Member : 첫 줄 둘째 줄", term.toLine());
        assertEquals("- 회원 = Member : 첫 줄…", term.toLine(3));
        String edited = GlossaryMarkdown.update(text,
                java.util.List.of(new GlossaryMarkdown.Edit(2, GlossaryMarkdown.DESCRIPTION, "가\n\n나|다 "),
                new GlossaryMarkdown.Edit(2, GlossaryMarkdown.TERM, "정\n회원")));
        assertTrue(edited, edited.contains("| 정 회원 | Member | 가<br><br>나\\|다 |"));
        assertEquals("가\n\n나|다", GlossaryMarkdown.parse(edited).getFirst().description());
        // Line breaks in sheet cells survive the round trip, while titles and names are read as one line
        java.util.List<java.util.List<String>> rows =
                java.util.List.of(java.util.List.of("한국어", "영문\n이름", "설명"), java.util.List.of("수\n강", "Course", "가\n나"));
        String copy = GlossaryMarkdown.replaceTables("", "", rows);
        assertEquals("가\n나", GlossaryMarkdown.rows(copy).get(1).get(2));
        assertEquals("수 강", GlossaryMarkdown.parse(copy).getFirst().word());
    }

    @Test
    public void readsTablesWithoutOuterPipes() {
        String text = "용어 | 코드 | 설명\n---|---|---\n회원 | Member | 가입한 사람\n주문 | Order |\n\n본문 | 문장\n";
        assertEquals(List.of("회원", "주문"), GlossaryMarkdown.parse(text).stream().map(Term::word).toList());
        String edited = GlossaryMarkdown.append(GlossaryMarkdown.update(text, 3, GlossaryMarkdown.DESCRIPTION, "산 것"),
                List.of(new Term("쿠폰", "Coupon", "")));
        assertEquals("용어 | 코드 | 설명\n---|---|---\n회원 | Member | 가입한 사람\n| 주문 | Order | 산 것 |\n| 쿠폰 | Coupon |  |\n\n본문 | 문장\n",
                edited);
        assertEquals(3, GlossaryMarkdown.parse(GlossaryMarkdown.addColumn(edited, "비고")).size());
        // A quote, a list, and a sentence above a line are not tables
        for (String line : List.of("> 용어 | 코드", "- 용어 | 코드", "    용어 | 코드")) {
            assertFalse(line, GlossaryMarkdown.hasTable(line + "\n---|---\n회원 | Member\n"));
        }
        assertFalse(GlossaryMarkdown.hasTable("용어 | 코드 | 설명을 적는다\n---|---\n"));
    }

    @Test
    public void skipsTablesInsideComments() {
        String old = "<!--\n| 용어 | 코드 |\n|---|---|\n| 옛말 | Old |\n-->\n", table = "| 용어 | 코드 |\n|---|---|\n| 회원 | Member |\n";
        assertEquals(List.of("회원"), GlossaryMarkdown.parse(old + table).stream().map(Term::word).toList());
        assertEquals(old + table + "| 쿠폰 | Coupon |\n", GlossaryMarkdown.append(old + table, List.of(new Term("쿠폰", "Coupon", ""))));
        // A comment on one line, or a mark inside a code block, hides nothing after it
        assertEquals(1, GlossaryMarkdown.parse("<!-- 메모 -->\n" + table).size());
        assertEquals(1, GlossaryMarkdown.parse("```\n<!--\n```\n" + table).size());
    }
}
