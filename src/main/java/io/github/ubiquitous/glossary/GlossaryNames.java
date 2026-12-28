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

/** Makes name candidates from the glossary alone, without AI, by replacing terms in a name with their code names. */
public final class GlossaryNames {

    private static final Pattern WORD = Pattern.compile("\\p{Lo}[\\p{Lo}\\p{Lm}\\p{M}]*|\\p{Lu}+(?!\\p{Ll})|\\p{Lu}?\\p{Ll}+|[0-9]+");

    /**
     * {@code from} is a list of lowercase words and {@code code} the code name to use instead. {@code standard} marks
     * an expression that must not be replaced.
     */
    private record Replacement(List<String> from, String code, boolean standard) {
    }

    /** An expression that matched some words of a name. {@code plural} means that the name has it in the plural. */
    private record Match(Replacement replacement, boolean plural) {
        int size() {
            return replacement.from.size();
        }
    }

    /** Looked up by the first word. */
    private final Map<String, List<Replacement>> replacements = new HashMap<>();

    GlossaryNames(List<Term> glossary) {
        for (Term term : glossary) {
            // A field path such as employee.id or an enum constant cannot be inserted as part of a name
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

    /** Suggests a changed name when it contains an expression to replace. */
    public List<String> suggest(String name) {
        String replaced = replace(name, 0, false);
        return replaced.equals(name) ? List.of() : List.of(replaced);
    }

    /**
     * Replaces terms left in a name made by the AI with their code names. This happens before the user chooses, so only
     * certain cases are replaced: nothing changes when several terms could apply, and the first word of a method is a
     * verb, so it is not replaced with a noun.
     */
    public String correct(String name, String kind) {
        boolean method = kind.toLowerCase(Locale.ROOT).contains("method") || kind.toLowerCase(Locale.ROOT).contains("function");
        return replace(name, method ? 1 : 0, true);
    }

    /** Swaps only the words to replace. Unrelated parts keep their spelling, such as ID in customerID. */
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

    /** Tries longer expressions first; among equal lengths, exact matches and standard terms come first. */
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
        // '권한 그룹' (permission group) must be found before '권한' (permission)
        matches.sort(Comparator.comparingInt((Match match) -> String.join("", match.replacement.from).length()).reversed()
                .thenComparing(Match::plural).thenComparing(match -> !match.replacement.standard));
        Match first = matches.getFirst();
        if (first.replacement.standard || !onlyCertain) return first;
        boolean certain = matches.stream().filter(match -> match.replacement.from.equals(first.replacement.from))
                .allMatch(match -> match.replacement.code.equalsIgnoreCase(first.replacement.code));
        return certain ? first : new Match(new Replacement(first.replacement.from, first.replacement.code, true), first.plural);
    }

    /**
     * Possible singulars of a word that may be plural. They are only compared with glossary words, so wrong ones do no
     * harm.
     */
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

    /** Writes the replacement in the naming style of the original (camelCase, PascalCase, snake_case or constant). */
    private static String spell(Match found, String name, int from) {
        String code = found.plural ? plural(found.replacement.code) : found.replacement.code;
        boolean upper = name.matches(".*\\p{Lu}.*"), lower = name.matches(".*\\p{Ll}.*");
        if (upper && !lower && name.length() > 1) return String.join("_", words(code)).toUpperCase(Locale.ROOT);
        if (!upper && name.contains("_")) return String.join("_", words(code));
        char first = name.charAt(from);
        // Scripts without letter case, such as Hangul, are decided by whether a word comes before
        boolean capital = Character.isUpperCase(first) || !Character.isLowerCase(first) && from > 0
                && Character.isLetterOrDigit(name.charAt(from - 1));
        if (capital) return Character.toUpperCase(code.charAt(0)) + code.substring(1);
        // APIKey becomes apiKey, not aPIKey
        int head = words(code).getFirst().length();
        return code.substring(0, head).toLowerCase(Locale.ROOT) + code.substring(head);
    }

    static List<String> words(String text) {
        return WORD.matcher(text).results().map(MatchResult::group).map(word -> word.toLowerCase(Locale.ROOT)).toList();
    }
}
