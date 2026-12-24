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
        assertEquals(List.of(new Term("회원", "Member", "강의를 수강하는 사용자", "", 4)), GlossaryMarkdown.parse(SIMPLE));
    }

    @Test
    public void 여러_표에서_용어_표만_읽는다() {
        assertEquals(List.of(new Term("협력사", "Party", "외부 회사", "거래처, 고객사", 4),
                new Term("재직", "ACTIVE", "", "", 12)), GlossaryMarkdown.parse(DETAILED));
    }

    @Test
    public void 첫_용어_표의_형식에_맞춰_추가한다() {
        String result = GlossaryMarkdown.append(DETAILED, List.of(new Term("견적", "Quotation", "A|B\n금액")));
        assertTrue(result, result.contains("| 거래처, 고객사 |\n| 견적 | `Quotation` | A\\|B 금액 |  |\n\n| 항목"));
        assertEquals("A|B 금액", GlossaryMarkdown.parse(result).get(1).description());
        assertEquals(DETAILED, result.replace("| 견적 | `Quotation` | A\\|B 금액 |  |\n", ""));
    }

    @Test
    public void 표가_없으면_새로_만든다() {
        String result = GlossaryMarkdown.append("# 용어 사전\n", List.of(new Term("강의", "Course", "교육과정")));
        assertEquals(List.of(new Term("강의", "Course", "교육과정", "", 4)), GlossaryMarkdown.parse(result));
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
        assertEquals(List.of(GlossaryMarkdown.TERM, GlossaryMarkdown.CODE, GlossaryMarkdown.DESCRIPTION, GlossaryMarkdown.AVOID, "담당", "메모"), GlossaryMarkdown.columns(FREE));
        assertEquals(List.of("담당", GlossaryMarkdown.TERM, GlossaryMarkdown.CODE, "메모"), GlossaryMarkdown.newTermColumns(FREE));
        String added = GlossaryMarkdown.append(FREE, List.of(new Term("쿠폰", "Coupon", "", "", -1, java.util.Map.of("담당", "마케팅"))));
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
}
