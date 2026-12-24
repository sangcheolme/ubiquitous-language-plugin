package io.github.ubiquitous.glossary;

import java.util.Map;

/**
 * 용어 사전의 한 행. 한국어와 영어만 필수다. line은 파일 안의 0부터 시작하는 줄 번호다.
 * extras는 사용자가 자유롭게 더한 열의 값이며, 열 제목으로 찾는다. AI에는 보내지 않는다.
 */
public record Term(String korean, String english, String description, String avoid, int line,
                   Map<String, String> extras) {

    public Term(String korean, String english, String description, String avoid, int line) {
        this(korean, english, description, avoid, line, Map.of());
    }

    public Term(String korean, String english, String description) {
        this(korean, english, description, "", -1);
    }

    /** 열 제목에 해당하는 값. */
    public String get(String column) {
        return switch (column) {
            case GlossaryMarkdown.KOREAN -> korean;
            case GlossaryMarkdown.ENGLISH -> english;
            case GlossaryMarkdown.DESCRIPTION -> description;
            case GlossaryMarkdown.AVOID -> avoid;
            default -> extras.getOrDefault(column, "");
        };
    }

    /** AI에 보내는 한 줄. */
    public String toLine() {
        return "- " + korean + " = " + english + (description.isEmpty() ? "" : " : " + description)
                + (avoid.isEmpty() ? "" : " (비권장: " + avoid + ")");
    }
}
