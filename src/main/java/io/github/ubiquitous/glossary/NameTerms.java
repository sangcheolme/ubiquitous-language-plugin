package io.github.ubiquitous.glossary;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntConsumer;
import java.util.function.Predicate;
import org.jetbrains.annotations.Nullable;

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
        return walk(name, index -> { });
    }

    /**
     * The parts of a name that no glossary term covers, such as Coupon in applyCoupon. Neighboring words are joined.
     * The first word of a method is a verb and is left out, like the words that {@code ordinary} accepts and other forms of a
     * term, such as Enrolled for Enrollment.
     */
    public static List<String> unknown(String name, boolean method, List<Term> terms, Predicate<String> ordinary) {
        List<String> words = GlossaryNames.words(name);
        Set<Integer> uncovered = new HashSet<>();
        new NameTerms(terms).walk(name, uncovered::add);
        Set<String> known = new HashSet<>();
        for (Term term : terms) {
            for (String text : List.of(term.code(), term.word())) {
                List<String> parts = GlossaryNames.words(text);
                if (parts.size() == 1) known.addAll(roots(parts.getFirst()));
            }
        }
        uncovered.removeIf(index -> !Collections.disjoint(roots(words.get(index)), known));
        List<String> found = new ArrayList<>();
        StringBuilder part = new StringBuilder();
        for (int i = method ? 1 : 0; i <= words.size(); i++) {
            if (i < words.size() && uncovered.contains(i) && !ordinary.test(words.get(i))) {
                part.append(Character.toUpperCase(words.get(i).charAt(0))).append(words.get(i).substring(1));
            } else if (!part.isEmpty()) {
                found.add(part.toString());
                part.setLength(0);
            }
        }
        return found;
    }

    /**
     * What may remain of an English word without its ending, so that enrolled and enrollment share a root. Comparing only
     * the first letters would take contact and contract for the same word.
     */
    private static Set<String> roots(String word) {
        Set<String> forms = new HashSet<>(GlossaryNames.singulars(word));
        forms.add(word);
        Set<String> roots = new HashSet<>();
        for (String form : forms) {
            roots.add(root(form));
            for (String ending : List.of("ed", "ing", "ment", "ion", "ation")) {
                if (form.endsWith(ending) && form.length() - ending.length() >= 3) {
                    roots.add(root(form.substring(0, form.length() - ending.length())));
                }
            }
            if (form.endsWith("ied")) roots.add(root(form.substring(0, form.length() - 3) + "y"));
        }
        return roots;
    }

    /** Evens out settle and settl, and cancell and cancel. */
    private static String root(String word) {
        return word.length() < 4 ? word : word.replaceAll("e$", "").replaceAll("([a-z])\\1$", "$1");
    }

    /**
     * The term with its code name spelled as in the name, or null when the name does not use it. For
     * calculateMarginRate and ProfitMarginRate the code name becomes MarginRate.
     */
    public static @Nullable Term spelled(String name, Term term) {
        if (uses(name, term)) return term;
        String common = common(name, term.code());
        return common.isEmpty() ? null : Term.of(term.get(GlossaryMarkdown.TYPE), term.word(), common, term.description());
    }

    /** Reports the index of each word that no term covers. */
    private List<Term> walk(String name, IntConsumer uncovered) {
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
            if (longest == 0) uncovered.accept(i);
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
