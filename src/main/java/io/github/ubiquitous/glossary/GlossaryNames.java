package io.github.ubiquitous.glossary;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/** AI 없이 사전만으로 이름 후보를 만든다. 이름 속의 용어를 사전의 코드 이름으로 바꾼다. */
public final class GlossaryNames {

    private static final Pattern WORD = Pattern.compile("\\p{Lo}[\\p{Lo}\\p{Lm}\\p{M}]*|\\p{Lu}+(?!\\p{Ll})|\\p{Lu}?\\p{Ll}+|[0-9]+");

    /** from은 소문자 단어들, code는 대신 쓸 코드 이름이다. standard는 바꾸지 않아야 하는 표현을 뜻한다. */
    private record Replacement(List<String> from, String code, boolean standard) {
    }

    /** 이름의 단어 몇 개와 맞은 표현. plural이면 이름에는 복수형으로 적혀 있다. */
    private record Match(Replacement replacement, boolean plural) {
        int size() {
            return replacement.from.size();
        }
    }

    /** 첫 단어로 찾는다. */
    private final Map<String, List<Replacement>> replacements = new HashMap<>();

    GlossaryNames(List<Term> glossary) {
        for (Term term : glossary) {
            // employee.id 같은 필드 경로나 enum 상수는 이름의 일부로 끼워 넣을 수 없다
            String code = term.code().contains(" ") ? Term.codeOf(term.code()) : term.code();
            if (!code.matches("[A-Za-z]*[a-z][A-Za-z0-9]*")) continue;
            add(code, code, true);
            add(term.word(), code, false);
        }
    }

    private void add(String from, String code, boolean standard) {
        List<String> words = words(from.replaceAll("(?<=\\p{Lo})\\s+(?=\\p{Lo})", ""));
        if (words.isEmpty()) return;
        replacements.computeIfAbsent(words.getFirst(), key -> new ArrayList<>())
                .add(new Replacement(words, code, standard || words.equals(words(code))));
    }

    /** 바꿀 표현이 있으면 바꾼 이름을 제안한다. */
    public List<String> suggest(String name) {
        String replaced = replace(name, 0, false);
        return replaced.equals(name) ? List.of() : List.of(replaced);
    }

    /**
     * AI가 지은 이름에 남은 용어를 코드 이름으로 바꾼다. 사용자가 고르기 전에 바꾸므로 확실한 경우만 바꾼다.
     * 기준 용어가 둘 이상이면 그대로 두고, 메서드의 첫 단어는 동사이므로 명사인 용어로 바꾸지 않는다.
     */
    public String correct(String name, String kind) {
        boolean method = kind.toLowerCase(Locale.ROOT).contains("method") || kind.toLowerCase(Locale.ROOT).contains("function");
        return replace(name, method ? 1 : 0, true);
    }

    /** 바꿀 단어만 갈아 끼운다. customerID의 ID처럼 관계없는 부분의 표기는 그대로 둔다. */
    private String replace(String name, int start, boolean onlyCertain) {
        List<MatchResult> parts = WORD.matcher(name).results().toList();
        List<String> words = words(name);
        StringBuilder result = new StringBuilder();
        int copied = 0;
        for (int i = start; i < words.size(); ) {
            Match found = find(words, i, onlyCertain);
            if (found != null && !found.replacement.standard) {
                int from = parts.get(i).start();
                result.append(name, copied, from).append(spell(found, name, from));
                copied = parts.get(i + found.size() - 1).end();
            }
            i += found == null ? 1 : found.size();
        }
        return result.append(name, copied, name.length()).toString();
    }

    /** 긴 표현을 먼저, 길이가 같으면 그대로 맞는 것과 기준 용어를 먼저 찾는다. */
    private Match find(List<String> words, int start, boolean onlyCertain) {
        Set<String> keys = new LinkedHashSet<>(List.of(words.get(start)));
        keys.addAll(singulars(words.get(start)));
        List<Match> matches = new ArrayList<>();
        for (String key : keys) {
            for (Replacement replacement : replacements.getOrDefault(key, List.of())) {
                int last = start + replacement.from.size() - 1;
                if (last >= words.size() || !replacement.from.subList(0, last - start).equals(words.subList(start, last))) continue;
                String expected = replacement.from.getLast();
                if (expected.equals(words.get(last))) matches.add(new Match(replacement, false));
                else if (singulars(words.get(last)).contains(expected)) matches.add(new Match(replacement, true));
            }
        }
        if (matches.isEmpty()) return null;
        // '권한 그룹'을 '권한'보다 먼저 찾아야 한다
        matches.sort(Comparator.comparingInt((Match match) -> String.join("", match.replacement.from).length()).reversed()
                .thenComparing(Match::plural).thenComparing(match -> !match.replacement.standard));
        Match first = matches.getFirst();
        if (first.replacement.standard || !onlyCertain) return first;
        boolean certain = matches.stream().filter(match -> match.replacement.from.equals(first.replacement.from))
                .allMatch(match -> match.replacement.code.equalsIgnoreCase(first.replacement.code));
        return certain ? first : new Match(new Replacement(first.replacement.from, first.replacement.code, true), first.plural);
    }

    /** 복수형일 수 있는 단어의 단수 후보. 사전에 있는 말과 비교만 하므로 틀린 후보가 섞여도 된다. */
    static List<String> singulars(String word) {
        if (word.length() < 4 || !word.matches("[a-z]+s")) return List.of();
        List<String> found = new ArrayList<>(List.of(word.substring(0, word.length() - 1)));
        if (word.endsWith("es")) found.add(word.substring(0, word.length() - 2));
        if (word.endsWith("ies")) found.add(word.substring(0, word.length() - 3) + "y");
        return found;
    }

    private static String plural(String word) {
        if (word.matches("(?i).*[^aeiou]y")) return word.substring(0, word.length() - 1) + "ies";
        if (word.matches("(?i).*(ss|us|is|x|z|ch|sh)")) return word + "es";
        return word.endsWith("s") ? word : word + "s";
    }

    /** 원래 이름의 표기법(camelCase, PascalCase, snake_case, 상수)에 맞춰 대신 쓸 말을 적는다. */
    private static String spell(Match found, String name, int from) {
        String code = found.plural ? plural(found.replacement.code) : found.replacement.code;
        boolean upper = name.matches(".*\\p{Lu}.*"), lower = name.matches(".*\\p{Ll}.*");
        if (upper && !lower && name.length() > 1) return String.join("_", words(code)).toUpperCase(Locale.ROOT);
        if (!upper && name.contains("_")) return String.join("_", words(code));
        char first = name.charAt(from);
        // 한글처럼 대소문자가 없으면 앞에 다른 단어가 있는지로 정한다
        boolean capital = Character.isUpperCase(first) || !Character.isLowerCase(first) && from > 0 && Character.isLetterOrDigit(name.charAt(from - 1));
        if (capital) return Character.toUpperCase(code.charAt(0)) + code.substring(1);
        // APIKey는 aPIKey가 아니라 apiKey가 된다
        int head = words(code).getFirst().length();
        return code.substring(0, head).toLowerCase(Locale.ROOT) + code.substring(head);
    }

    static List<String> words(String text) {
        return WORD.matcher(text).results().map(MatchResult::group).map(word -> word.toLowerCase(Locale.ROOT)).toList();
    }
}
