package io.github.ubiquitous.discover;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Collects names declared in the code and picks words that could be terms, without AI. To cover many languages it looks
 * for lines that look like declarations instead of parsing, so some names are missed and some are extra.
 */
public final class Vocabulary {

    /**
     * A term candidate. {@code name} is the name without technical words, and {@code names} are the real names
     * containing it.
     */
    public record Candidate(String name, int files, boolean type, List<String> names, List<String> comments, String path) {
        String toLine() {
            return "- " + name + " (" + (type ? "type, " : "") + files + (files == 1 ? " file)" : " files)") + " names: "
                    + String.join(", ", names)
                    + (comments.isEmpty() ? "" : " | comments: " + String.join(" / ", comments));
        }
    }

    private static final class Entry {
        private final String name;
        private final Set<String> files = new HashSet<>();
        private final Set<String> names = new LinkedHashSet<>(), comments = new LinkedHashSet<>();
        private boolean type;
        private String path;

        private Entry(String name) {
            this.name = name;
        }
    }

    private static final int MAX_LINE = 500, MAX_COMMENT = 150, MAX_NAMES = 5, MAX_COMMENTS = 2, MAX_WORDS = 4;

    private static final Pattern TYPE =
            Pattern.compile("\\b(?:(?:class|interface|enum|record|struct|trait|object|protocol|type)\\s+"
                    // defmodule Shop.Order in Elixir
                    + "|defmodule\\s+(?:\\w+\\.)*)([A-Z]\\w*)");
    private static final Pattern TABLE =
            Pattern.compile("(?i)\\bcreate\\s+table\\s+(?:if\\s+not\\s+exists\\s+)?(?:[`\"\\w]+\\.)?[`\"]?(\\w+)");
    private static final List<Pattern> MEMBERS = List.of(
            // fun enroll(, const course =
            Pattern.compile("\\b(?:fun|def|func|function|val|var|let|const)\\s+([A-Za-z_]\\w*)"),
            // course: Course
            Pattern.compile("\\b([a-z_]\\w*)\\??\\s*:\\s*[A-Z]\\w*"),
            // Course *course; const Course& course in C and C++
            Pattern.compile("\\b[A-Z]\\w*(?:<[^;(){}]*>)?(?:\\s*[*&]+\\s*)([A-Za-z_]\\w*)\\s*(?=[(=;,){]|$)"),
            // - (void)enroll:(Student *)student in Objective-C
            Pattern.compile("^[-+]\\s*\\([^)]*\\)\\s*([A-Za-z_]\\w*)"),
            // Course course; List<Course> courses =
            Pattern.compile("(?<![\\w.])(?!(?:return|new|throw|throws|else|case|in|instanceof|extends|implements|permits|goto|await|yield"
                    + "|class|interface|enum|record|struct|trait|object|protocol|type)\\b)"
                    + "[A-Za-z_][\\w.]*+(?:<[^;(){}]*>)?(?:\\[])*\\s+([A-Za-z_]\\w*)\\s*(?=[(=;,){]|$)"));
    private static final Pattern WORD = Pattern.compile("[A-Z]+(?![a-z])|[A-Z]?[a-z]+");
    private static final Pattern STRING = Pattern.compile("\"(?:[^\"\\\\]|\\\\.)*+\"|'(?:[^'\\\\]|\\\\.)*+'");

    /**
     * Technical words and general verbs at the start or end of a name. Words that are also business terms are left for
     * the AI to judge.
     */
    private static final Set<String> TECHNICAL = Set.copyOf(List.of(("""
            service controller repository impl dto request response req res config configuration factory builder handler mapper
            converter util utils helper exception error test tests entity vo id ids list map set array collection count info data
            manager client api dao listener filter interceptor validator application app main base abstract default properties
            provider adapter port usecase command query result view page component context key value name type types status
            facade resolver scheduler job task runner processor store cache registry
            get find fetch load read save write create make build add insert update modify change delete remove check validate
            is has can should to from by of with at on for and or not all in as the a an init run execute process handle do
            convert parse format print log logger start stop open close send receive on set put post patch use
            new old current first last next prev previous index idx size length max min num number str string int integer long
            boolean bool double float object json xml html http url uri path file stream buffer temp tmp date time created
            updated deleted modified now args arg param params item items element node it self this void var val obj
            equals hash code hashcode serial version uid override column row text message msg input output options props state
            """).strip().split("\\s+")));

    private final Map<String, Entry> entries = new HashMap<>();
    private int files;

    /** Languages with lines such as #include. In others, such as Python, # starts a comment. */
    private static final Pattern PREPROCESSED =
            Pattern.compile("(?i).*\\.(?:c|h|cc|cpp|cxx|c\\+\\+|hh|hpp|hxx|h\\+\\+|inl|ino|m|mm|cu|cs|swift)");
    private static final Pattern DIRECTIVE =
            Pattern.compile("#\\s*(?:include|import|define|undef|ifdef|ifndef|endif|pragma)\\b.*"
                    + "|#(?:if|elif|else|error|region|endregion)\\b.*");

    /** Collects the declarations of one file and the comments right above them. */
    public void add(String path, String text) {
        files++;
        List<String> comment = new ArrayList<>();
        boolean inComment = false, preprocessed = PREPROCESSED.matcher(path).matches();
        for (String raw : text.split("\n")) {
            String line = raw.strip();
            if (line.isEmpty() || line.length() > MAX_LINE) continue;
            if (preprocessed && !inComment && DIRECTIVE.matcher(line).matches()) {
                comment.clear();
                continue;
            }
            boolean start = line.startsWith("/*");
            if (inComment || start || line.startsWith("//") || line.startsWith("--") || line.startsWith("#") && !line.startsWith("#[")) {
                // A new block replaces the previous one so that separate comments are not joined
                if (start) comment.clear();
                String words = line.replaceAll("^(?:/\\*+|\\*+/|\\*+|//+|--+|#+)", "").replaceAll("\\*+/$", "")
                        .replaceAll("<[^>]*>|\\{@\\w+ ([^}]*)}", "$1").strip();
                if (!words.isEmpty() && !words.startsWith("@") && !words.matches(".*[;{}]$")) comment.add(words);
                inComment = (inComment || start) && !line.contains("*/");
                continue;
            }
            if (line.startsWith("@") && !line.matches("@(?:interface|protocol|property)\\b.*") && !line.contains(" class ")
                    && !line.matches(".*\\)\\s+\\w.*")) continue;
            if (!line.matches("(?:import|package|using|from|namespace)\\b.*")) declarations(path, line, comment);
            comment.clear();
        }
    }

    private void declarations(String path, String line, List<String> above) {
        String code = STRING.matcher(line).replaceAll("\"\"");
        List<String> comment = above;
        int trailing = code.indexOf("//");
        if (trailing >= 0) {
            // Removing strings shifted the offsets, so take the last comment of the original line
            if (above.isEmpty()) comment = List.of(line.substring(line.lastIndexOf("//") + 2).strip());
            code = code.substring(0, trailing);
        }
        Set<String> found = new LinkedHashSet<>();
        for (Pattern pattern : List.of(TYPE, TABLE)) {
            Matcher matcher = pattern.matcher(code);
            while (matcher.find()) if (found.add(matcher.group(1)))
                put(path, matcher.group(1), true, found.size() == 1 ? comment : List.of());
        }
        for (Pattern pattern : MEMBERS) {
            Matcher matcher = pattern.matcher(code);
            // When a line declares several names, the comment belongs to the first
            while (matcher.find()) if (found.add(matcher.group(1)))
                put(path, matcher.group(1), false, found.size() == 1 ? comment : List.of());
        }
    }

    private void put(String path, String identifier, boolean type, List<String> comment) {
        List<String> words = words(identifier);
        if (words.isEmpty() || words.size() > MAX_WORDS) return;
        StringBuilder name = new StringBuilder();
        for (String word : words) name.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        Entry entry = entries.computeIfAbsent(String.join(" ", words), key -> new Entry(name.toString()));
        entry.files.add(path);
        if (entry.names.size() < MAX_NAMES) entry.names.add(identifier);
        if (entry.path == null || type && !entry.type) entry.path = path;
        entry.type |= type;
        String text = String.join(" ", comment);
        if (!text.isBlank() && entry.comments.size() < MAX_COMMENTS) {
            entry.comments.add(text.length() > MAX_COMMENT ? text.substring(0, MAX_COMMENT) + "…" : text);
        }
    }

    /** Splits into lowercase words and strips technical words from both ends. The last word becomes singular. */
    static List<String> words(String identifier) {
        List<String> words = new ArrayList<>(WORD.matcher(identifier).results().map(match -> match.group().toLowerCase(Locale.ROOT))
                .toList());
        while (!words.isEmpty() && technical(words.getLast())) words.removeLast();
        while (!words.isEmpty() && technical(words.getFirst())) words.removeFirst();
        if (!words.isEmpty()) words.set(words.size() - 1, singular(words.getLast()));
        return words;
    }

    /** Whether a lowercase word is a technical or general one that says nothing about the business. */
    public static boolean technical(String word) {
        return word.length() < 2 || TECHNICAL.contains(word);
    }

    private static String singular(String word) {
        if (word.length() > 4 && word.endsWith("ies")) return word.substring(0, word.length() - 3) + "y";
        if (word.matches(".*(sses|xes|ches|shes)")) return word.substring(0, word.length() - 2);
        return word.length() > 3 && word.endsWith("s") && !word.matches(".*(ss|us|is)") ? word.substring(0, word.length() - 1) : word;
    }

    public int files() {
        return files;
    }

    /** Puts words found in many files and type names first. Leaves out the names in {@code known}. */
    public List<Candidate> candidates(Set<String> known) {
        return entries.values().stream().filter(entry -> !known.contains(entry.name.toLowerCase(Locale.ROOT)))
                .map(entry -> new Candidate(entry.name, entry.files.size(), entry.type, List.copyOf(entry.names),
                        List.copyOf(entry.comments), entry.path))
                .sorted(Comparator.comparingInt((Candidate candidate) ->
                        -(candidate.files + (candidate.type ? 5 : 0) + (candidate.comments.isEmpty() ? 0 : 1)))
                        .thenComparing(Candidate::name)).toList();
    }
}
