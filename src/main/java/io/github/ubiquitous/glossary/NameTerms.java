package io.github.ubiquitous.glossary;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Finds terms inside names in the code. MemberService contains Member. */
public final class NameTerms {

    private record Entry(List<String> words, Term term) {
    }

    /** Looked up by the first word. */
    private final Map<String, List<Entry>> entries = new HashMap<>();

    NameTerms(List<Term> glossary) {
        for (Term term : glossary) {
            Set<List<String>> forms = new LinkedHashSet<>();
            for (String text : List.of(term.code(), term.abbreviation(), term.word())) {
                // Names in Hangul have no spaces
                forms.add(GlossaryNames.words(text.replaceAll("(?<=\\p{Lo})\\s+(?=\\p{Lo})", "")));
            }
            for (List<String> words : forms) {
                if (!words.isEmpty()) entries.computeIfAbsent(words.getFirst(), key -> new ArrayList<>()).add(new Entry(words, term));
            }
        }
    }

    /**
     * Returns terms in the order they appear in the name. Where 'order item' matches, 'order' is not reported
     * separately. A verb is found only as the first word of a name that starts in lowercase, such as findMember.
     */
    public List<Term> in(String name) {
        List<String> words = GlossaryNames.words(name);
        Set<Term> found = new LinkedHashSet<>();
        boolean verb = !name.isEmpty() && Character.isLowerCase(name.charAt(0));
        for (int i = 0; i < words.size(); ) {
            int longest = 0;
            List<Term> terms = new ArrayList<>();
            Set<String> keys = new LinkedHashSet<>(List.of(words.get(i)));
            keys.addAll(GlossaryNames.singulars(words.get(i)));
            for (String key : keys) {
                for (Entry entry : entries.getOrDefault(key, List.of())) {
                    int size = entry.words.size();
                    if (size < longest || entry.term.isVerb() && (i > 0 || !verb) || !matches(entry.words, words, i)) continue;
                    if (size > longest) terms.clear();
                    longest = size;
                    terms.add(entry.term);
                }
            }
            found.addAll(terms);
            i += Math.max(1, longest);
        }
        return List.copyOf(found);
    }

    /** The terms whose words appear as they are in a name. Stricter than {@link #uses}, so settings is not Settlement. */
    public static List<Term> in(String name, List<Term> terms) {
        return new NameTerms(terms).in(name);
    }

    /** Whether a name uses this term. A verb form counts too, such as settleMonth for Settlement. */
    public static boolean uses(String name, Term term) {
        if (!new NameTerms(List.of(term)).in(name).isEmpty()) return true;
        List<String> words = GlossaryNames.words(name), parts = GlossaryNames.words(term.code());
        return !parts.isEmpty() && parts.stream().allMatch(part -> words.stream().anyMatch(word -> sameStem(part, word)));
    }

    /**
     * Words are treated as related when the first four letters are equal or one starts with the other, like pay and
     * payment.
     */
    private static boolean sameStem(String one, String other) {
        int same = 0;
        while (same < Math.min(one.length(), other.length()) && one.charAt(same) == other.charAt(same)) same++;
        return same >= 4 || same >= 3 && same == Math.min(one.length(), other.length()) || one.equals(other);
    }

    /**
     * The longest part of a code name shared with a name. For calculateMarginRate and ProfitMarginRate it is
     * MarginRate. Sharing only one of several words changes the meaning, so that gives an empty string.
     */
    public static String common(String name, String code) {
        List<String> words = GlossaryNames.words(name), parts = GlossaryNames.words(code);
        // If splitting drops characters, the position to cut is unknown
        if (String.join("", parts).length() != code.length()) return "";
        for (int size = parts.size(); size > 1; size--) {
            for (int from = 0; from + size <= parts.size(); from++) {
                if (Collections.indexOfSubList(words, parts.subList(from, from + size)) < 0) continue;
                int start = String.join("", parts.subList(0, from)).length();
                String found = code.substring(start, start + String.join("", parts.subList(from, from + size)).length());
                return Character.isUpperCase(code.charAt(0)) ? Character.toUpperCase(found.charAt(0)) + found.substring(1) : found;
            }
        }
        return "";
    }

    /** The last word may be plural. */
    private static boolean matches(List<String> expected, List<String> words, int start) {
        int last = start + expected.size() - 1;
        if (last >= words.size() || !expected.subList(0, last - start).equals(words.subList(start, last))) return false;
        return expected.getLast().equals(words.get(last)) || GlossaryNames.singulars(words.get(last)).contains(expected.getLast());
    }
}
