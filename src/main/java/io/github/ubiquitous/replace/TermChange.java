package io.github.ubiquitous.replace;

import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/** 사전에서 고친 표기 하나. other는 같은 용어의 바뀌지 않은 다른 언어 표기다. */
public record TermChange(String from, String to, String other) {

    private static final Pattern WORD = Pattern.compile("[가-힣]+|[A-Z]+(?![a-z])|[A-Z]?[a-z]+|[0-9]+");

    /**
     * 표기법과 복수형이 달라도 이전 용어를 찾는다. SalesOrder는 salesOrders, SALES_ORDER, sales-order에 모두 맞는다.
     * order를 찾을 때 border나 orderly처럼 다른 단어의 일부인 곳은 제외한다.
     */
    public Pattern pattern() {
        List<String> words = WORD.matcher(from).results().map(MatchResult::group).toList();
        if (words.isEmpty()) return Pattern.compile(Pattern.quote(from));
        if (from.matches(".*[가-힣].*")) {
            return Pattern.compile(String.join("\\s*", words.stream().map(Pattern::quote).toList()));
        }
        String upper = String.join("[_\\-. ]?", words.stream().map(String::toUpperCase).toList());
        StringBuilder mixed = new StringBuilder();
        for (String word : words) {
            String lower = word.toLowerCase();
            mixed.append(mixed.isEmpty() ? "" : "[_\\-. ]?");
            char first = lower.charAt(0);
            // 소문자 바로 뒤에서 시작하려면 대문자여야 새 단어다
            mixed.append(mixed.isEmpty() ? "(?:" + Character.toUpperCase(first) + "|(?<![A-Za-z])" + first + ")"
                    : "[" + Character.toUpperCase(first) + first + "]").append(lower.substring(1));
        }
        return Pattern.compile("(?<![A-Z])" + plural(upper, true) + "(?![A-Z])|" + plural(mixed.toString(), false) + "(?![a-z])");
    }

    private static String plural(String word, boolean upper) {
        String ies = word.toLowerCase().endsWith("y") ? "|" + word.substring(0, word.length() - 1) + "ies" : "";
        String result = "(?:" + word + "(?:s|es)?" + ies + ")";
        return upper ? result.replace("(?:s|es)?", "(?:S|ES)?").replace("ies)", "IES)") : result;
    }
}
