package io.github.ubiquitous.glossary;

import io.github.ubiquitous.Texts;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 용어 사전 파일의 '이름 규칙' 제목 아래에 팀이 적은 규칙. 용어로 나타낼 수 없는 규칙을 문장으로 적는다. */
public final class NamingRules {

    /** 추천할 때마다 함께 보내므로 길이를 제한한다. */
    public static final int MAX = 2_000;

    private static final Set<String> TITLES = Set.of(
            Texts.in("ko", "rules.title").toLowerCase(Locale.ROOT), Texts.in("en", "rules.title").toLowerCase(Locale.ROOT));
    private static final Pattern HEADING = Pattern.compile("^ {0,3}(#{1,6})\\s+(.*?)\\s*#*\\s*$");
    /** 이미 목록이거나 목록에 딸린 줄. */
    private static final Pattern LISTED = Pattern.compile("^(\\s+\\S|[-*+]\\s|\\d+[.)]\\s).*");
    private static final Pattern BULLET = Pattern.compile("^[-*+]\\s+(.*)$");

    /** title은 제목 줄, end는 규칙이 끝난 다음 줄이다. */
    private record Section(int title, int end) {
    }

    private NamingRules() {
    }

    /** 파일에 적힌 그대로의 규칙. 없으면 빈 글이다. */
    public static String read(String markdown) {
        String[] lines = markdown.split("\n", -1);
        Section section = find(lines);
        return section == null ? "" : String.join("\n", List.of(lines).subList(section.title + 1, section.end)).strip();
    }

    /** AI에 보낼 규칙. 파일에 직접 길게 적었으면 제한을 넘기 전의 줄까지만 보낸다. */
    static String limited(String rules) {
        if (rules.length() <= MAX) return rules;
        int end = rules.lastIndexOf('\n', MAX);
        return rules.substring(0, end < 0 ? MAX : end).strip();
    }

    /** 화면에서 한 줄에 하나씩 고치도록 목록 표시를 뗀다. 목록이 아닌 글이 섞여 있으면 그대로 둔다. */
    public static String toLines(String rules) {
        List<Matcher> bullets = rules.lines().filter(line -> !line.isBlank()).map(BULLET::matcher).toList();
        return bullets.stream().allMatch(Matcher::matches)
                ? bullets.stream().map(bullet -> bullet.group(1)).collect(Collectors.joining("\n")) : rules;
    }

    /** 화면에서 적은 줄을 목록으로 만든다. */
    public static String toList(String text) {
        return text.strip().lines().map(String::stripTrailing)
                .map(line -> line.isBlank() || LISTED.matcher(line).matches() ? line : "- " + line).collect(Collectors.joining("\n"));
    }

    /** 규칙을 바꾼다. 처음 적을 때는 용어 표 앞에 제목을 만들고, 비우면 제목까지 지운다. */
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
        // 표가 '이름 규칙' 아래에 놓이지 않도록, 표를 묶는 제목이 없으면 함께 만든다
        if (level(lines.get(at)) != 2) lines.addAll(at, List.of(termsTitle(), ""));
        insert(lines, at, title, body);
        return String.join("\n", lines);
    }

    /** 문서 끝에 새 용어 표를 붙일 수 있게 한다. 규칙만 있는 문서면 표를 묶는 제목을 더한다. */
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

    /** 용어 표가 들어 있는 가장 큰 단락의 첫 줄. 문서의 제목인 #은 단락으로 보지 않는다. */
    private static int startOf(List<String> lines, int table) {
        int start = table;
        // 원본을 연결했으면 표 위에 표시와 안내가 있다
        for (int i = table - 1; i >= 0 && (lines.get(i).isBlank() || lines.get(i).startsWith(">") || isMark(lines.get(i))); i--) {
            if (isMark(lines.get(i))) start = i;
        }
        boolean[] code = GlossaryMarkdown.fenced(lines.toArray(String[]::new));
        for (int i = start - 1; i >= 0; i--) {
            int level = code[i] ? 0 : level(lines.get(i));
            if (level == 1) break;
            if (level > 0) start = i;
            if (level == 2) break;
        }
        return start;
    }

    private static Section find(String[] lines) {
        boolean[] code = GlossaryMarkdown.fenced(lines);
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
            // 용어 표가 바로 이어지면 표와 표의 제목은 규칙이 아니다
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
