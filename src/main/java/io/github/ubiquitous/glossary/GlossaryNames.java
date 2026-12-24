package io.github.ubiquitous.glossary;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/** AI 없이 사전만으로 이름 후보를 만든다. 이름 속의 비권장 표현과 팀의 용어를 사전의 코드 이름으로 바꾼다. */
public final class GlossaryNames {

    private static final Pattern WORD = Pattern.compile("\\p{Lo}[\\p{Lo}\\p{Lm}\\p{M}]*|\\p{Lu}+(?!\\p{Ll})|\\p{Lu}?\\p{Ll}+|[0-9]+");

    /** standard는 사전의 코드 이름 자체를 뜻하며, 다른 용어의 비권장 표현과 겹쳐도 바꾸지 않게 한다. */
    private record Replacement(List<String> from, List<String> to, boolean standard, Term term) {
    }

    /** 첫 단어로 찾는다. */
    private final Map<String, List<Replacement>> replacements = new HashMap<>();

    GlossaryNames(List<Term> glossary) {
        for (Term term : glossary) {
            // employee.id 같은 필드 경로나 enum 상수는 이름의 일부로 끼워 넣을 수 없다
            if (!term.code().matches("[A-Za-z]*[a-z][A-Za-z0-9]*")) continue;
            List<String> to = words(term.code());
            add(term.code(), to, true, term);
            add(term.word(), to, false, term);
            for (String avoid : term.avoid().replaceAll("\\([^)]*\\)", "").split("[,/]")) {
                add(avoid, to, false, term);
            }
        }
        // '권한 그룹'을 '권한'보다 먼저 찾아야 한다
        for (List<Replacement> list : replacements.values()) {
            list.sort(Comparator.comparingInt((Replacement replacement) ->
                    String.join("", replacement.from).length()).reversed()
                    .thenComparing(replacement -> !replacement.standard));
        }
    }

    private void add(String from, List<String> to, boolean standard, Term term) {
        List<String> words = words(from.replaceAll("(?<=\\p{Lo})\\s+(?=\\p{Lo})", ""));
        if (words.isEmpty()) return;
        replacements.computeIfAbsent(words.getFirst(), key -> new ArrayList<>())
                .add(new Replacement(words, to, standard, term));
    }

    /** 바꿀 표현이 있으면 바꾼 이름을 제안한다. */
    public List<String> suggest(String name) {
        String replaced = replace(name, 0, false);
        return replaced.equals(name) ? List.of() : List.of(replaced);
    }

    /**
     * AI가 지은 이름에 남은 비권장 표현을 기준 용어로 바꾼다. 사용자가 고르기 전에 바꾸므로 확실한 경우만 바꾼다.
     * 기준 용어가 둘 이상이면 그대로 두고, 메서드의 첫 단어는 동사이므로 명사인 용어로 바꾸지 않는다.
     */
    public String correct(String name, String kind) {
        boolean method = kind.toLowerCase().contains("method") || kind.toLowerCase().contains("function");
        return replace(name, method ? 1 : 0, true);
    }

    /** 이름에 들어 있는 비권장 표현과 대신 쓸 용어. */
    public record Finding(String expression, Term term) {
    }

    public List<Finding> check(String name) {
        List<String> words = words(name);
        List<Finding> findings = new ArrayList<>();
        for (int i = 0; i < words.size(); ) {
            Replacement found = find(words, i, false);
            if (found != null && !found.standard && !found.from.equals(found.to)) findings.add(new Finding(String.join(" ", found.from), found.term));
            i += found == null ? 1 : found.from.size();
        }
        return findings;
    }

    private String replace(String name, int start, boolean onlyCertain) {
        List<String> words = words(name);
        if (words.size() <= start) return name;
        List<String> result = new ArrayList<>(words.subList(0, start));
        for (int i = start; i < words.size(); ) {
            Replacement found = find(words, i, onlyCertain);
            if (found == null) {
                result.add(words.get(i++));
            } else {
                result.addAll(found.to);
                i += found.from.size();
            }
        }
        return result.equals(words) ? name : join(result, name);
    }

    private Replacement find(List<String> words, int start, boolean onlyCertain) {
        Replacement found = null;
        for (Replacement replacement : replacements.getOrDefault(words.get(start), List.of())) {
            int end = start + replacement.from.size();
            if (end > words.size() || !replacement.from.equals(words.subList(start, end))) continue;
            if (found == null) {
                found = replacement;
                if (found.standard || !onlyCertain) return found;
            } else if (replacement.from.equals(found.from) && !replacement.to.equals(found.to)) {
                return new Replacement(found.from, found.from, true, found.term);
            }
        }
        return found;
    }

    private static List<String> words(String text) {
        return WORD.matcher(text).results().map(MatchResult::group).map(String::toLowerCase).toList();
    }

    /** 원래 이름의 표기법(camelCase, PascalCase, snake_case, 상수)을 따른다. */
    private static String join(List<String> words, String original) {
        boolean upper = original.matches(".*[A-Z].*") && !original.matches(".*[a-z].*");
        if (original.contains("_") || upper && original.length() > 1) {
            String snake = String.join("_", words);
            return upper ? snake.toUpperCase() : snake;
        }
        String pascal = String.join("", words.stream().map(GlossaryNames::capitalize).toList());
        return Character.isUpperCase(original.charAt(0)) ? pascal
                : Character.toLowerCase(pascal.charAt(0)) + pascal.substring(1);
    }

    private static String capitalize(String word) {
        return Character.toUpperCase(word.charAt(0)) + word.substring(1);
    }
}
