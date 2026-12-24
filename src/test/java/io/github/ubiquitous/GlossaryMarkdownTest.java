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
}
