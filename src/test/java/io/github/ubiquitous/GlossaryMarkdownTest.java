package io.github.ubiquitous;

import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.Term;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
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
    public void 볼드_머리글을_읽는다() {
        assertEquals(List.of(new Term("회원", "Member", "강의를 수강하는 사용자", 4)), GlossaryMarkdown.parse(SIMPLE));
    }

    @Test
    public void 여러_표에서_용어_표만_읽는다() {
        assertEquals(List.of(new Term("협력사", "Party", "외부 회사", 4, java.util.Map.of("비권장/혼용 표현", "거래처, 고객사")),
                new Term("재직", "ACTIVE", "", 12)), GlossaryMarkdown.parse(DETAILED));
    }

    @Test
    public void 첫_용어_표의_형식에_맞춰_추가한다() {
        String result = GlossaryMarkdown.append(DETAILED, List.of(new Term("견적", "Quotation", "A|B\n금액")));
        assertTrue(result, result.contains("| 거래처, 고객사 |\n| 견적 | `Quotation` | A\\|B<br>금액 |  |\n\n| 항목"));
        assertEquals("A|B\n금액", GlossaryMarkdown.parse(result).get(1).description());
        assertEquals(DETAILED, result.replace("| 견적 | `Quotation` | A\\|B<br>금액 |  |\n", ""));
    }

    @Test
    public void 표가_없으면_새로_만든다() {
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
    public void 정해지지_않은_열도_읽고_새_용어에_적는다() {
        Term vendor = GlossaryMarkdown.parse(FREE).getFirst();
        assertEquals(java.util.Map.of("담당", "정산팀", "메모", "a|b"), vendor.extras());
        assertEquals(List.of(GlossaryMarkdown.TERM, GlossaryMarkdown.CODE, GlossaryMarkdown.DESCRIPTION, "담당", "메모"), GlossaryMarkdown.columns(FREE));
        assertEquals(List.of("담당", GlossaryMarkdown.TERM, GlossaryMarkdown.CODE, "메모"), GlossaryMarkdown.newTermColumns(FREE));
        String added = GlossaryMarkdown.append(FREE, List.of(new Term("쿠폰", "Coupon", "", -1, java.util.Map.of("담당", "마케팅"))));
        assertTrue(added, added.contains("| 회원팀 | 회원 | `Member` |\n| 마케팅 | 쿠폰 | Coupon |  |\n"));
    }

    @Test
    public void 한_칸만_고치고_꾸밈과_나머지_줄은_지킨다() {
        String english = GlossaryMarkdown.update(FREE, 2, GlossaryMarkdown.CODE, "Party");
        assertEquals(FREE.replace("Vendor", "Party"), english);
        assertTrue(GlossaryMarkdown.update(FREE, 3, "메모", "x|y").contains("| 회원팀 | 회원 | `Member` | x\\|y |\n"));
        org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> GlossaryMarkdown.update(FREE, 9, "메모", "x"));
        org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> GlossaryMarkdown.update(FREE, 0, GlossaryMarkdown.CODE, "x"));
    }

    @Test
    public void 고른_행만_지운다() {
        assertEquals(List.of("회원"), GlossaryMarkdown.parse(GlossaryMarkdown.delete(FREE, List.of(2, 9)))
                .stream().map(Term::word).toList());
    }

    @Test
    public void 모든_용어_표에_열을_더한다() {
        String result = GlossaryMarkdown.addColumn(FREE, "예시");
        assertTrue(result, result.contains("| 담당 | 용어 | 코드 | 메모 | 예시 |\n| :-- | --- | --- | --- | --- |\n"));
        assertTrue(result, result.contains("| 한국어 | 영어 | 예시 |\n| --- | --- | --- |\n| 강의 | Course |  |\n"));
        assertEquals(result, GlossaryMarkdown.addColumn(result, "예시"));
        assertEquals(3, GlossaryMarkdown.parse(result).size());
        assertEquals("새 뜻", GlossaryMarkdown.parse(GlossaryMarkdown.update(
                GlossaryMarkdown.addColumn(FREE, "의미"), 9, GlossaryMarkdown.DESCRIPTION, "새 뜻")).getLast().description());
    }

    @Test
    public void 코드_블록_안의_표는_용어로_읽지_않는다() {
        String table = "| 한국어 | 영어 |\n|---|---|\n| %s | %s |\n";
        for (String mark : List.of("```", "~~~~")) {
            String text = mark + "md\n" + table.formatted("예", "Sample") + mark + "\n\n" + table.formatted("회원", "Member");
            assertEquals(List.of("Member"), GlossaryMarkdown.parse(text).stream().map(Term::code).toList());
        }
    }

    @Test
    public void 비권장_열은_내용을_지키고_일반_열로_다룬다() {
        String text = "| 비권장 용어 | 용어 | 코드 | Avoid codes |\n|---|---|---|---|\n| 거래처 | 협력사 | Party | Vendor |\n";
        Term term = GlossaryMarkdown.parse(text).getFirst();
        assertEquals(new Term("협력사", "Party", "", 2, java.util.Map.of("비권장 용어", "거래처", "Avoid codes", "Vendor")), term);
        assertEquals("- 협력사 = Party", term.toLine());
        assertTrue(GlossaryMarkdown.append(text, List.of(new Term("회원", "Member", ""))).startsWith(text));
    }

    @Test
    public void 분류와_축약어를_읽어_AI에_알려_준다() {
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
        // 사용자가 '분류' 열을 더하면 파일에는 적은 제목 그대로 남는다
        assertTrue(GlossaryMarkdown.addColumn("| 명칭 | 영문명 |\n|---|---|\n| 회원 | Member |\n", "분류").startsWith("| 명칭 | 영문명 | 분류 |\n"));
    }

    private static final String CODELESS = "| Term | Description |\n|---|---|\n| Refund | money back |\n| Sales order | a purchase |\n";

    @Test
    public void 영어가_아닌_말로_고치면_쓰던_코드_이름을_적어_둔다() {
        for (String word : List.of("환불", "Refund/Return", "3D Model")) {
            String result = GlossaryMarkdown.merge(CODELESS, List.of(new GlossaryMarkdown.Edit(2, GlossaryMarkdown.TERM, word)), List.of());
            assertEquals(List.of("Refund", "SalesOrder"), GlossaryMarkdown.parse(result).stream().map(Term::code).toList());
            assertEquals(word, GlossaryMarkdown.parse(result).getFirst().word());
        }
        String renamed = GlossaryMarkdown.merge(CODELESS, List.of(new GlossaryMarkdown.Edit(2, GlossaryMarkdown.TERM, "Payback")), List.of());
        assertEquals(CODELESS.replace("Refund", "Payback"), renamed);
        String both = GlossaryMarkdown.merge(CODELESS, List.of(new GlossaryMarkdown.Edit(2, GlossaryMarkdown.TERM, "환불"),
                new GlossaryMarkdown.Edit(2, GlossaryMarkdown.CODE, "Payback")), List.of());
        assertEquals("Payback", GlossaryMarkdown.parse(both).getFirst().code());
    }

    @Test
    public void 읽을_수_없는_행만_빼고_센다() {
        String text = CODELESS + "| 쿠폰 | a discount |\n|  |  |\n";
        assertEquals(List.of("Refund", "Sales order"), GlossaryMarkdown.parse(text).stream().map(Term::word).toList());
        assertEquals(1, GlossaryMarkdown.unread(text));
        assertEquals(0, GlossaryMarkdown.unread(CODELESS));
    }

    @Test
    public void 여러_줄_설명을_지킨다() {
        String text = "| 한국어 | 영어 | 설명 |\n|---|---|---|\n| 회원 | Member | 첫 줄<br/>둘째 줄 |\n";
        Term term = GlossaryMarkdown.parse(text).getFirst();
        assertEquals("첫 줄\n둘째 줄", term.description());
        assertEquals("- 회원 = Member : 첫 줄 둘째 줄", term.toLine());
        assertEquals("- 회원 = Member : 첫 줄…", term.toLine(3));
        String edited = GlossaryMarkdown.update(text, java.util.List.of(new GlossaryMarkdown.Edit(2, GlossaryMarkdown.DESCRIPTION, "가\n\n나|다 "),
                new GlossaryMarkdown.Edit(2, GlossaryMarkdown.TERM, "정\n회원")));
        assertTrue(edited, edited.contains("| 정 회원 | Member | 가<br><br>나\\|다 |"));
        assertEquals("가\n\n나|다", GlossaryMarkdown.parse(edited).getFirst().description());
        // 시트의 칸에서 바꾼 줄도 그대로 오가고, 제목과 이름은 한 줄로 읽는다
        java.util.List<java.util.List<String>> rows = java.util.List.of(java.util.List.of("한국어", "영문\n이름", "설명"), java.util.List.of("수\n강", "Course", "가\n나"));
        String copy = GlossaryMarkdown.replaceTables("", "", rows);
        assertEquals("가\n나", GlossaryMarkdown.rows(copy).get(1).get(2));
        assertEquals("수 강", GlossaryMarkdown.parse(copy).getFirst().word());
    }
}
