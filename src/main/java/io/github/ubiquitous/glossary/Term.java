package io.github.ubiquitous.glossary;

import io.github.ubiquitous.Texts;

import java.util.List;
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

    /**
     * AI가 제안한 분류를 사전의 표기에 맞춘다. AI는 한국어 용어에도 분류를 entity처럼 영어로 적을 때가 있다.
     * 사전에 같은 분류가 있으면 그 표기를 쓰고, 분류를 영어로만 적어 온 사전에서는 한국어로 바꾸지 않는다.
     */
    public static String typeFor(String type, String word, List<Term> glossary) {
        String proposed = type.strip();
        List<String> used = glossary.stream().map(term -> term.get(GlossaryMarkdown.TYPE)).filter(each -> !each.isEmpty()).toList();
        for (String each : used) if (each.equalsIgnoreCase(proposed)) return each;
        List<String> english = List.of(Texts.in("en", "term.types").split(","));
        for (int i = 0; i < english.size(); i++) {
            if (!english.get(i).equalsIgnoreCase(proposed)) continue;
            boolean korean = korean(word) && (used.isEmpty() || used.stream().anyMatch(Term::korean));
            return korean ? Texts.in("ko", "term.types").split(",")[i] : english.get(i);
        }
        return proposed;
    }

    private static boolean korean(String text) {
        return text.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HANGUL);
    }

    /** 코드 이름을 적지 않은 영어 동사 change는 Change로 읽히므로 메서드에 쓰는 모양으로 돌려놓는다. */
    public String codeInNames() {
        return isVerb() && !code.isEmpty() ? Character.toLowerCase(code.charAt(0)) + code.substring(1) : code;
    }

    /** AI에 보내는 한 줄. */
    public String toLine() {
        return toLine(Integer.MAX_VALUE);
    }

    /** 설명은 앞에서부터 max글자까지만 넣는다. 용어를 많이 보낼 때 긴 설명 때문에 느려지지 않게 한다. */
    public String toLine(int max) {
        String description = GlossaryMarkdown.oneLine(this.description);
        if (description.length() > max) description = description.substring(0, description.offsetByCodePoints(0, description.codePointCount(0, max))) + "…";
        String type = get(GlossaryMarkdown.TYPE), abbreviation = abbreviation();
        return "- " + word + " = " + codeInNames() + (abbreviation.isEmpty() ? "" : " (abbreviation: " + abbreviation + ")")
                + (type.isEmpty() ? "" : " [" + type + "]") + (description.isEmpty() ? "" : " : " + description);
    }
}
