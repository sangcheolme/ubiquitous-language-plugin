package io.github.ubiquitous.replace;

import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.Term;

import java.util.List;
import java.util.Locale;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/**
 * One spelling edited in the glossary. {@code other} is the unchanged other spelling of the same term, or empty when
 * there is none to keep.
 */
public record TermChange(String from, String to, String other) {

    private static final Pattern WORD = Pattern.compile("\\p{Lo}[\\p{Lo}\\p{Lm}\\p{M}]*|\\p{Lu}+(?!\\p{Ll})|\\p{Lu}?\\p{Ll}+|[0-9]+");

    /** The change of one spelling of a term to {@code value}. {@code now} is the term read again after the edit. */
    public static TermChange of(Term term, String column, String value, Term now) {
        String other = column.equals(GlossaryMarkdown.TERM) ? GlossaryMarkdown.CODE : GlossaryMarkdown.TERM;
        TermChange change = new TermChange(term.get(column), value, "");
        // In an English-only glossary the term and the code name are the same word, so there is no other spelling to
        // keep
        boolean keep = term.get(other).equals(now.get(other)) && !change.pattern().matcher(term.get(other)).find();
        return keep ? new TermChange(change.from, value, term.get(other)) : change;
    }

    /**
     * Finds the old term in any naming style and in the plural. SalesOrder matches salesOrders, SALES_ORDER and
     * sales-order. When looking for order, parts of other words such as border and orderly are left out.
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
            // Right after a lowercase letter, only an uppercase letter starts a new word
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
