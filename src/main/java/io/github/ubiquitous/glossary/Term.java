package io.github.ubiquitous.glossary;

import java.util.Map;

/**
 * 용어 사전의 한 행. word는 팀이 쓰는 말이고 code는 코드에 쓰는 영어 표기다. line은 파일 안의 0부터 시작하는 줄 번호다.
 * extras는 사용자가 자유롭게 더한 열의 값이며, 열 제목으로 찾는다. AI에는 보내지 않는다.
 */
public record Term(String word, String code, String description, String avoid, int line,
                   Map<String, String> extras) {

    public Term {
        if (code.isEmpty()) code = codeOf(word);
    }

    public Term(String word, String code, String description, String avoid, int line) {
        this(word, code, description, avoid, line, Map.of());
    }

    public Term(String word, String code, String description) {
        this(word, code, description, "", -1);
    }

    /** 영어로 적은 용어는 코드 이름을 따로 적지 않아도 된다. Sales order는 SalesOrder가 된다. 영어가 아니면 빈 문자열이다. */
    public static String codeOf(String word) {
        if (!word.matches("[A-Za-z][A-Za-z0-9]*([ _-]+[A-Za-z0-9]+)*")) return "";
        StringBuilder code = new StringBuilder();
        for (String part : word.split("[ _-]+")) code.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        return code.toString();
    }

    /** 열에 해당하는 값. */
    public String get(String column) {
        return switch (column) {
            case GlossaryMarkdown.TERM -> word;
            case GlossaryMarkdown.CODE -> code;
            case GlossaryMarkdown.DESCRIPTION -> description;
            case GlossaryMarkdown.AVOID -> avoid;
            default -> extras.getOrDefault(column, "");
        };
    }

    /** AI에 보내는 한 줄. */
    public String toLine() {
        return "- " + word + " = " + code + (description.isEmpty() ? "" : " : " + description)
                + (avoid.isEmpty() ? "" : " (avoid: " + avoid + ")");
    }
}
