package io.github.ubiquitous.glossary;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 마크다운 표로 작성한 용어 사전을 읽고 고친다. 고치는 행 외의 내용은 그대로 둔다. */
public final class GlossaryMarkdown {

    /** 파일의 열 제목이 '기준 용어'나 '의미'처럼 달라도 역할이 같으면 이 이름으로 부른다. */
    public static final String KOREAN = "한국어";
    public static final String ENGLISH = "영어";
    public static final String DESCRIPTION = "설명";
    public static final String AVOID = "비권장";

    private static final String NEW_TABLE = "| 한국어 | 영어 | 설명 |\n|---|---|---|\n";
    /** 셀 전체를 감싼 강조와 코드 표시. */
    private static final Pattern DECORATED = Pattern.compile("(\\*\\*`|\\*\\*|`)([^`*]+)(`\\*\\*|\\*\\*|`)");

    private GlossaryMarkdown() {
    }

    /** 용어 표 하나. names는 열 순서대로 적은 이름이며, end는 마지막 행의 다음 줄이다. */
    private record Table(int header, int end, List<String> names) {

        int index(String name) {
            return names.indexOf(name);
        }
    }

    /** 한 칸에 적을 값. */
    public record Edit(int line, String column, String value) {
    }

    /** 표 머리글의 열 이름. 한국어와 영어 열이 없으면 용어 표가 아니므로 null이다. */
    private static List<String> names(List<String> header) {
        List<String> names = columnNames(header);
        return names.contains(KOREAN) && names.contains(ENGLISH) ? names : null;
    }

    /** 제목의 표현이 달라도 역할을 알 수 있으면 기본 열 이름으로 바꾼다. */
    public static List<String> columnNames(List<String> header) {
        List<String> names = new ArrayList<>();
        for (String title : header) {
            String name = title.toLowerCase();
            if (!names.contains(AVOID) && has(name, "비권장", "혼용", "금지", "avoid")) names.add(AVOID);
            else if (!names.contains(ENGLISH) && has(name, "영어", "영문", "코드", "english", "code")) names.add(ENGLISH);
            else if (!names.contains(DESCRIPTION) && has(name, "설명", "의미", "정의", "description", "definition")) names.add(DESCRIPTION);
            else if (!names.contains(KOREAN) && has(name, "한국어", "한글", "용어", "korean", "term")) names.add(KOREAN);
            else names.add(title);
        }
        return names;
    }

    private static boolean has(String name, String... keywords) {
        for (String keyword : keywords) if (name.contains(keyword)) return true;
        return false;
    }

    private static List<Table> tables(String[] lines) {
        List<Table> tables = new ArrayList<>();
        for (int i = 0; i + 1 < lines.length; i++) {
            if (!isRow(lines[i]) || !lines[i + 1].contains("|")
                    || !lines[i + 1].strip().matches("\\|?[\\s:|-]*-[\\s:|-]*")) continue;
            List<String> names = names(cells(lines[i]));
            if (names == null) continue;
            int end = i + 2;
            while (end < lines.length && isRow(lines[end])) end++;
            tables.add(new Table(i, end, names));
            i = end - 1;
        }
        return tables;
    }

    public static List<Term> parse(String markdown) {
        List<Term> terms = new ArrayList<>();
        String[] lines = lines(markdown);
        for (Table table : tables(lines)) {
            for (int row = table.header + 2; row < table.end; row++) {
                List<String> cells = cells(lines[row]);
                Map<String, String> values = new LinkedHashMap<>();
                for (int i = 0; i < table.names.size(); i++) {
                    values.putIfAbsent(table.names.get(i), i < cells.size() ? cells.get(i) : "");
                }
                String korean = values.remove(KOREAN), english = values.remove(ENGLISH);
                String description = values.remove(DESCRIPTION), avoid = values.remove(AVOID);
                values.remove("");
                if (korean.isEmpty() || english.isEmpty()) continue;
                terms.add(new Term(korean, english, description == null ? "" : description,
                        avoid == null ? "" : avoid, row, values));
            }
        }
        return terms;
    }

    /** 모든 용어 표에 있는 열을 합친 목록. 기본 네 열은 표에 없어도 넣는다. */
    public static List<String> columns(String markdown) {
        Set<String> columns = new LinkedHashSet<>(List.of(KOREAN, ENGLISH, DESCRIPTION, AVOID));
        for (Table table : tables(lines(markdown))) columns.addAll(table.names);
        columns.remove("");
        return List.copyOf(columns);
    }

    /** 새 용어가 들어갈 첫 번째 용어 표의 열. */
    public static List<String> newTermColumns(String markdown) {
        List<Table> tables = tables(lines(markdown));
        return tables.isEmpty() ? List.of(KOREAN, ENGLISH, DESCRIPTION)
                : tables.getFirst().names.stream().filter(name -> !name.isEmpty()).distinct().toList();
    }

    /** 첫 번째 용어 표의 끝에 용어를 추가한다. 용어 표가 없으면 문서 끝에 새 표를 만든다. */
    public static String append(String markdown, List<Term> newTerms) {
        if (newTerms.isEmpty()) return markdown;
        String[] lines = lines(markdown);
        List<Table> tables = tables(lines);
        if (tables.isEmpty()) {
            String before = markdown.stripTrailing();
            return append(before + (before.isEmpty() ? "" : "\n\n") + NEW_TABLE, newTerms);
        }
        Table table = tables.getFirst();
        boolean codeStyle = table.end > table.header + 2
                && rawCell(lines[table.header + 2], table.index(ENGLISH)).startsWith("`");
        List<String> result = new ArrayList<>(List.of(lines));
        int at = table.end;
        for (Term term : newTerms) {
            result.add(at++, row(table.names.stream().map(name -> {
                String value = escape(term.get(name));
                return codeStyle && name.equals(ENGLISH) ? "`" + value + "`" : value;
            }).toList()));
        }
        return String.join("\n", result);
    }

    /** 한 칸만 고친다. 이 행이 있는 표에 열이 없으면 예외를 던진다. */
    public static String update(String markdown, int line, String column, String value) {
        return update(markdown, List.of(new Edit(line, column, value)));
    }

    public static String update(String markdown, List<Edit> edits) {
        String[] lines = lines(markdown);
        List<Table> tables = tables(lines);
        for (Edit edit : edits) {
            Table table = tableAt(tables, edit.line);
            int index = table.index(edit.column);
            if (index < 0) {
                throw new IllegalArgumentException("이 용어가 있는 표에는 '" + edit.column + "' 열이 없습니다. 먼저 열을 추가하세요.");
            }
            List<String> cells = rawCells(lines[edit.line]);
            while (cells.size() < table.names.size()) cells.add("");
            Matcher decorated = DECORATED.matcher(cells.get(index));
            String text = escape(edit.value);
            cells.set(index, decorated.matches() && !text.isEmpty() ? decorated.group(1) + text + decorated.group(3) : text);
            lines[edit.line] = row(cells);
        }
        return String.join("\n", lines);
    }

    /** 여러 용어를 한꺼번에 고치고 추가한다. 값을 적을 표에 열이 없으면 먼저 더한다. */
    public static String merge(String markdown, List<Edit> edits, List<Term> newTerms) {
        List<Table> tables = tables(lines(markdown));
        Set<String> missing = new LinkedHashSet<>();
        for (Edit edit : edits) if (tableAt(tables, edit.line).index(edit.column) < 0) missing.add(edit.column);
        List<String> target = newTermColumns(markdown);
        for (Term term : newTerms) {
            for (String column : List.of(DESCRIPTION, AVOID)) if (!term.get(column).isEmpty()) missing.add(column);
            term.extras().forEach((column, value) -> { if (!value.isEmpty()) missing.add(column); });
        }
        String result = markdown;
        for (String column : missing) {
            boolean edited = edits.stream().anyMatch(edit -> edit.column.equals(column)
                    && tableAt(tables, edit.line).index(column) < 0);
            if (edited || !target.contains(column)) result = addColumn(result, column);
        }
        return append(update(result, edits), newTerms);
    }

    public static String delete(String markdown, Collection<Integer> rows) {
        String[] lines = lines(markdown);
        List<Table> tables = tables(lines);
        rows.forEach(row -> tableAt(tables, row));
        List<String> result = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) if (!rows.contains(i)) result.add(lines[i]);
        return String.join("\n", result);
    }

    /** 어느 용어에나 값을 적을 수 있도록 모든 용어 표에 열을 더한다. 이미 있는 표는 건너뛴다. */
    public static String addColumn(String markdown, String title) {
        String[] lines = lines(markdown);
        List<Table> tables = tables(lines);
        if (tables.isEmpty()) {
            String before = markdown.stripTrailing();
            return addColumn(before + (before.isEmpty() ? "" : "\n\n") + NEW_TABLE, title);
        }
        String name = escape(title);
        for (Table table : tables) {
            List<String> header = cells(lines[table.header]);
            header.add(name.replace("\\|", "|"));
            String added = names(header).getLast();
            if (table.names.contains(added)) continue;
            for (int i = table.header; i < table.end; i++) {
                List<String> cells = rawCells(lines[i]);
                boolean separator = i == table.header + 1;
                while (cells.size() < table.names.size()) cells.add(separator ? "---" : "");
                cells.add(separator ? "---" : i == table.header ? name : "");
                lines[i] = row(cells);
            }
        }
        return String.join("\n", lines);
    }

    private static Table tableAt(List<Table> tables, int line) {
        for (Table table : tables) if (line >= table.header + 2 && line < table.end) return table;
        throw new IllegalArgumentException("용어 표의 행이 아닙니다: " + (line + 1));
    }

    private static String[] lines(String markdown) {
        return markdown.split("\n", -1);
    }

    private static boolean isRow(String line) {
        return line.strip().startsWith("|");
    }

    private static String row(List<String> cells) {
        return cells.stream().collect(Collectors.joining(" | ", "| ", " |"));
    }

    private static String escape(String text) {
        return text.replaceAll("\\s+", " ").replace("|", "\\|").strip();
    }

    private static List<String> rawCells(String line) {
        String text = line.strip();
        List<String> cells = new ArrayList<>(List.of((text.startsWith("|") ? text.substring(1) : text)
                .split("(?<!\\\\)\\|", -1)));
        if (cells.getLast().isBlank()) cells.removeLast();
        cells.replaceAll(String::strip);
        return cells;
    }

    private static String rawCell(String line, int index) {
        List<String> cells = rawCells(line);
        return index < cells.size() ? cells.get(index) : "";
    }

    private static List<String> cells(String line) {
        List<String> cells = rawCells(line);
        cells.replaceAll(cell -> cell.replace("**", "").replace("`", "").replace("\\|", "|").strip());
        return cells;
    }
}
