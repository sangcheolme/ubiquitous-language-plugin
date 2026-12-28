package io.github.ubiquitous.glossary;

import io.github.ubiquitous.Texts;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The rules the team wrote under the naming rules heading of the glossary file. They state in sentences what terms
 * cannot express.
 */
public final class NamingRules {

    /** The rules are sent with every suggestion, so their length is limited. */
    public static final int MAX = 2_000;

    private static final Set<String> TITLES = Set.of(
            Texts.in("ko", "rules.title").toLowerCase(Locale.ROOT), Texts.in("en", "rules.title").toLowerCase(Locale.ROOT));
    private static final Pattern HEADING = Pattern.compile("^ {0,3}(#{1,6})\\s+(.*?)\\s*#*\\s*$");
    /** A line that is already a list item or belongs to one. */
    private static final Pattern LISTED = Pattern.compile("^(\\s+\\S|[-*+]\\s|\\d+[.)]\\s).*");
    private static final Pattern BULLET = Pattern.compile("^[-*+]\\s+(.*)$");

    /** {@code title} is the heading line and {@code end} the line after the last rule. */
    private record Section(int title, int end) {
    }

    private NamingRules() {
    }

    /** The rules as written in the file, or an empty string. */
    public static String read(String markdown) {
        String[] lines = markdown.split("\n", -1);
        Section section = find(lines);
        return section == null ? "" : String.join("\n", List.of(lines).subList(section.title + 1, section.end)).strip();
    }

    /**
     * The rules to send to the AI. If someone wrote long rules directly in the file, only the lines within the limit
     * are sent.
     */
    static String limited(String rules) {
        if (rules.length() <= MAX) return rules;
        int end = rules.lastIndexOf('\n', MAX);
        return rules.substring(0, end < 0 ? MAX : end).strip();
    }

    /** Removes list marks so that rules can be edited one per line. Text that is not all a list stays as it is. */
    public static String toLines(String rules) {
        List<Matcher> bullets = rules.lines().filter(line -> !line.isBlank()).map(BULLET::matcher).toList();
        return bullets.stream().allMatch(Matcher::matches)
                ? bullets.stream().map(bullet -> bullet.group(1)).collect(Collectors.joining("\n")) : rules;
    }

    /** Turns the lines typed by the user into a list. */
    public static String toList(String text) {
        return text.strip().lines().map(String::stripTrailing)
                .map(line -> line.isBlank() || LISTED.matcher(line).matches() ? line : "- " + line).collect(Collectors.joining("\n"));
    }

    /**
     * Replaces the rules. The first time, creates a heading before the glossary table; empty rules remove the heading
     * too.
     */
    public static String write(String markdown, String rules) {
        List<String> lines = new ArrayList<>(List.of(markdown.split("\n", -1)));
        Section section = find(lines.toArray(String[]::new));
        List<String> body = rules.isBlank() ? List.of() : rules.strip().lines().toList();
        if (section != null) {
            List<String> old = lines.subList(section.title, section.end);
            String title = old.getFirst();
            old.clear();
            if (!body.isEmpty()) insert(lines, section.title, title, body);
            return String.join("\n", lines);
        }
        if (body.isEmpty()) return markdown;
        String title = "## " + Texts.get("rules.title");
        int table = GlossaryMarkdown.firstTable(markdown);
        if (table < 0) {
            String before = markdown.stripTrailing();
            return before + (before.isEmpty() ? "" : "\n\n") + title + "\n" + String.join("\n", body) + "\n";
        }
        int at = startOf(lines, table);
        // If no heading groups the tables, create one so that they do not end up under the naming rules
        if (level(lines.get(at)) != 2) lines.addAll(at, List.of(termsTitle(), ""));
        insert(lines, at, title, body);
        return String.join("\n", lines);
    }

    /**
     * Prepares the document for a new glossary table at its end. If it holds only rules, adds a heading for the tables.
     */
    static String beforeNewTable(String markdown) {
        String before = markdown.stripTrailing();
        if (before.isEmpty()) return "";
        String[] lines = before.split("\n", -1);
        Section section = find(lines);
        return before + "\n\n" + (section != null && section.end == lines.length ? termsTitle() + "\n\n" : "");
    }

    private static String termsTitle() {
        return "## " + Texts.get("rules.terms");
    }

    private static void insert(List<String> lines, int at, String title, List<String> body) {
        List<String> added = new ArrayList<>();
        if (at > 0 && !lines.get(at - 1).isBlank()) added.add("");
        added.add(title);
        added.addAll(body);
        added.add("");
        lines.addAll(at, added);
    }

    /**
     * The first line of the largest section that contains the glossary table. A level-one heading is the document
     * title, not a section.
     */
    private static int startOf(List<String> lines, int table) {
        int start = table;
        // With a linked source, there is a marker and a notice above the table
        for (int i = table - 1; i >= 0 && (lines.get(i).isBlank() || lines.get(i).startsWith(">") || isMark(lines.get(i))); i--) {
            if (isMark(lines.get(i))) start = i;
        }
        boolean[] code = GlossaryMarkdown.hidden(lines.toArray(String[]::new));
        for (int i = start - 1; i >= 0; i--) {
            int level = code[i] ? 0 : level(lines.get(i));
            if (level == 1) break;
            if (level > 0) start = i;
            if (level == 2) break;
        }
        return start;
    }

    private static Section find(String[] lines) {
        boolean[] code = GlossaryMarkdown.hidden(lines);
        for (int title = 0; title < lines.length; title++) {
            Matcher heading = HEADING.matcher(lines[title]);
            if (code[title] || !heading.matches() || !TITLES.contains(heading.group(2).toLowerCase(Locale.ROOT))) continue;
            int level = heading.group(1).length(), end = title + 1, inner = -1;
            int table = GlossaryMarkdown.firstTable(String.join("\n", List.of(lines).subList(end, lines.length)));
            int limit = table < 0 ? lines.length : end + table;
            for (; end < limit; end++) {
                int next = code[end] ? 0 : level(lines[end]);
                if (next > 0 && next <= level || isMark(lines[end])) return new Section(title, end);
                if (next > level) inner = end;
            }
            // If the glossary table follows directly, the table and its heading are not rules
            return new Section(title, table >= 0 && inner >= 0 ? inner : end);
        }
        return null;
    }

    private static int level(String line) {
        Matcher heading = HEADING.matcher(line);
        return heading.matches() ? heading.group(1).length() : 0;
    }

    private static boolean isMark(String line) {
        return line.startsWith("<!-- ubiquitous-language source=");
    }
}
