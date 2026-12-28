package io.github.ubiquitous.glossary;

import io.github.ubiquitous.Texts;

import java.util.List;
import java.util.Map;

/**
 * One row of the glossary. {@code word} is the word the team uses and {@code code} its English spelling in code. {@code
 * line} is the zero-based line in the file. {@code extras} holds the values of the other columns by title; of these,
 * only the type and the abbreviation are sent to the AI.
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

    /**
     * English terms need no separate code name: Sales order becomes SalesOrder. Returns an empty string when the word
     * is not English.
     */
    public static String codeOf(String word) {
        if (!word.matches("[A-Za-z][A-Za-z0-9]*([ _-]+[A-Za-z0-9]+)*")) return "";
        StringBuilder code = new StringBuilder();
        for (String part : word.split("[ _-]+")) code.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        return code.toString();
    }

    /** The value for a column. */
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

    /** Whether this is a verb the team agreed to use in method names. */
    public boolean isVerb() {
        return GlossaryMarkdown.isVerb(get(GlossaryMarkdown.TYPE));
    }

    /** A new term with a type. An empty {@code type} makes a term without one. */
    public static Term of(String type, String word, String code, String description) {
        return new Term(word, code, description, -1, type.isEmpty() ? Map.of() : Map.of(GlossaryMarkdown.TYPE, type));
    }

    /**
     * Adjusts a type suggested by the AI to the glossary's wording. The AI sometimes writes the type of a Korean term
     * in English, such as entity. If the glossary has the same type its spelling is used, and in a glossary with only
     * English types it is not turned into Korean.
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

    /**
     * An English verb without a code name, such as change, is read as Change, so this returns the form used in methods.
     */
    public String codeInNames() {
        return isVerb() && !code.isEmpty() ? Character.toLowerCase(code.charAt(0)) + code.substring(1) : code;
    }

    /** One line to send to the AI. */
    public String toLine() {
        return toLine(Integer.MAX_VALUE);
    }

    /**
     * Includes at most the first {@code max} characters of the description, so that long descriptions do not slow down
     * sending many terms.
     */
    public String toLine(int max) {
        String description = GlossaryMarkdown.oneLine(this.description);
        if (description.length() > max) description =
                description.substring(0, description.offsetByCodePoints(0, description.codePointCount(0, max))) + "…";
        String type = get(GlossaryMarkdown.TYPE), abbreviation = abbreviation();
        return "- " + word + " = " + codeInNames() + (abbreviation.isEmpty() ? "" : " (abbreviation: " + abbreviation + ")")
                + (type.isEmpty() ? "" : " [" + type + "]") + (description.isEmpty() ? "" : " : " + description);
    }
}
