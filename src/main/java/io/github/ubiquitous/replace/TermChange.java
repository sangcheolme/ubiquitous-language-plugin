package io.github.ubiquitous.replace;

import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.Term;

import java.util.List;
import java.util.Locale;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/** 사전에서 고친 표기 하나. other는 같은 용어의 바뀌지 않은 다른 표기이며, 그대로 둘 표기가 없으면 빈 문자열이다. */
public record TermChange(String from, String to, String other) {

    private static final Pattern WORD = Pattern.compile("\\p{Lo}[\\p{Lo}\\p{Lm}\\p{M}]*|\\p{Lu}+(?!\\p{Ll})|\\p{Lu}?\\p{Ll}+|[0-9]+");

    /** 용어의 한 표기를 value로 고친 변경. now는 고친 뒤 사전에서 다시 읽은 용어다. */
    public static TermChange of(Term term, String column, String value, Term now) {
        String other = column.equals(GlossaryMarkdown.TERM) ? GlossaryMarkdown.CODE : GlossaryMarkdown.TERM;
        TermChange change = new TermChange(term.get(column), value, "");
        // 영어만 쓰는 사전은 용어와 코드 이름이 같은 말이라, 남겨 둘 다른 표기가 없다
        boolean keep = term.get(other).equals(now.get(other)) && !change.pattern().matcher(term.get(other)).find();
        return keep ? new TermChange(change.from, value, term.get(other)) : change;
    }

    /**
     * 표기법과 복수형이 달라도 이전 용어를 찾는다. SalesOrder는 salesOrders, SALES_ORDER, sales-order에 모두 맞는다.
     * order를 찾을 때 border나 orderly처럼 다른 단어의 일부인 곳은 제외한다.
     */
    public Pattern pattern() {
        List<String> words = WORD.matcher(from).results().map(MatchResult::group).toList();
        if (words.isEmpty()) return Pattern.compile(Pattern.quote(from));
        if (from.matches(".*\\p{Lo}.*")) {
            return Pattern.compile(String.join("\\s*", words.stream().map(Pattern::quote).toList()));
        }
        String upper = String.join("[_\\-. ]?", words.stream().map(word -> word.toUpperCase(Locale.ROOT)).toList());
        StringBuilder mixed = new StringBuilder();
        for (String word : words) {
            String lower = word.toLowerCase(Locale.ROOT);
            mixed.append(mixed.isEmpty() ? "" : "[_\\-. ]?");
            char first = lower.charAt(0);
            // 소문자 바로 뒤에서 시작하려면 대문자여야 새 단어다
            mixed.append(mixed.isEmpty() ? "(?:" + Character.toUpperCase(first) + "|(?<!\\p{L})" + first + ")"
                    : "[" + Character.toUpperCase(first) + first + "]").append(lower.substring(1));
        }
        return Pattern.compile("(?<!\\p{Lu})" + plural(upper, true) + "(?!\\p{Lu})|" + plural(mixed.toString(), false) + "(?!\\p{Ll})");
    }

    private static String plural(String word, boolean upper) {
        String ies = word.toLowerCase(Locale.ROOT).endsWith("y") ? "|" + word.substring(0, word.length() - 1) + "ies" : "";
        String result = "(?:" + word + "(?:s|es)?" + ies + ")";
        return upper ? result.replace("(?:s|es)?", "(?:S|ES)?").replace("ies)", "IES)") : result;
    }
}
