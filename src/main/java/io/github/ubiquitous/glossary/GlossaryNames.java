package io.github.ubiquitous.glossary;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/** AI 없이 사전만으로 이름 후보를 만든다. 이름 속의 비권장 표현과 한국어 용어를 사전의 영어 표기로 바꾼다. */
public final class GlossaryNames {

    private static final Pattern WORD = Pattern.compile("[가-힣]+|[A-Z]+(?![a-z])|[A-Z]?[a-z]+|[0-9]+");

    private record Replacement(List<String> from, List<String> to) {
    }

    private GlossaryNames() {
    }

    public static List<String> suggest(String name, List<Term> glossary) {
        List<String> words = words(name);
        List<Replacement> replacements = new ArrayList<>();
        for (Term term : glossary) {
            // employee.id 같은 필드 경로나 enum 상수는 이름의 일부로 끼워 넣을 수 없다
            if (!term.english().matches("[A-Za-z]*[a-z][A-Za-z0-9]*")) continue;
            List<String> to = words(term.english());
            add(replacements, term.korean(), to);
            for (String avoid : term.avoid().replaceAll("\\([^)]*\\)", "").split("[,/]")) add(replacements, avoid, to);
        }
        // '권한 그룹'을 '권한'보다 먼저 찾아야 한다
        replacements.sort(Comparator.comparingInt((Replacement replacement) ->
                String.join("", replacement.from).length()).reversed());

        List<String> result = new ArrayList<>();
        boolean changed = false;
        for (int i = 0; i < words.size(); ) {
            Replacement found = null;
            for (Replacement replacement : replacements) {
                int end = i + replacement.from.size();
                if (end <= words.size() && replacement.from.equals(words.subList(i, end))) {
                    found = replacement;
                    break;
                }
            }
            if (found == null) {
                result.add(words.get(i++));
            } else {
                result.addAll(found.to);
                i += found.from.size();
                changed = true;
            }
        }
        return changed && !result.equals(words) ? List.of(join(result, name)) : List.of();
    }

    private static void add(List<Replacement> replacements, String from, List<String> to) {
        List<String> words = words(from.replaceAll("(?<=[가-힣])\\s+(?=[가-힣])", ""));
        if (!words.isEmpty()) replacements.add(new Replacement(words, to));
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
