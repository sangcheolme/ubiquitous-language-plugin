package io.github.ubiquitous.glossary;

import java.util.Map;

/**
 * 용어 사전의 한 행. word는 팀이 쓰는 말이고 code는 코드에 쓰는 영어 표기다. line은 파일 안의 0부터 시작하는 줄 번호다.
 * extras는 나머지 열의 값이며, 열 제목으로 찾는다. 그중 분류와 축약어만 AI에 보낸다.
 */
public record Term(String word, String code, String description, int line,
                   Map<String, String> extras) {

    public Term {
        if (code.isEmpty()) code = codeOf(word);
    }

    public Term(String word, String code, String description, int line) {
        this(word, code, description, line, Map.of());
    }

    public Term(String word, String code, String description) {
        this(word, code, description, -1);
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
            default -> extras.getOrDefault(column, "");
        };
    }

    public String abbreviation() {
        return get(GlossaryMarkdown.ABBREVIATION);
    }

    /** 팀이 메서드 이름에 쓰기로 정한 동사. */
    public boolean isVerb() {
        return GlossaryMarkdown.isVerb(get(GlossaryMarkdown.TYPE));
    }

    /** 분류를 함께 적은 새 용어. type이 비어 있으면 분류 없이 만든다. */
    public static Term of(String type, String word, String code, String description) {
        return new Term(word, code, description, -1, type.isEmpty() ? Map.of() : Map.of(GlossaryMarkdown.TYPE, type));
    }

    /** AI에 보내는 한 줄. */
    public String toLine() {
        String type = get(GlossaryMarkdown.TYPE), abbreviation = abbreviation();
        // 코드 이름을 적지 않은 영어 동사 change는 Change로 읽히므로 메서드에 쓰는 모양으로 돌려놓는다
        String name = isVerb() ? Character.toLowerCase(code.charAt(0)) + code.substring(1) : code;
        return "- " + word + " = " + name + (abbreviation.isEmpty() ? "" : " (abbreviation: " + abbreviation + ")")
                + (type.isEmpty() ? "" : " [" + type + "]") + (description.isEmpty() ? "" : " : " + description);
    }
}
