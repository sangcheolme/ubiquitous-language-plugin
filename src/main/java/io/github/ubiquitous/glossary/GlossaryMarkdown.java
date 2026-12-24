package io.github.ubiquitous.glossary;

import java.util.ArrayList;
import java.util.List;

/** 마크다운 표로 작성한 용어 사전을 읽고, 새 용어를 표에 덧붙인다. */
public final class GlossaryMarkdown {

    private static final String NEW_TABLE = "| 한국어 | 영어 | 설명 |\n|---|---|---|\n";

    private GlossaryMarkdown() {
    }

    /** 표 머리글에서 찾은 열 위치. 없는 열은 -1이다. */
    private record Columns(int korean, int english, int description, int avoid, int size) {

        static Columns of(List<String> header) {
            int korean = -1, english = -1, description = -1, avoid = -1;
            for (int i = 0; i < header.size(); i++) {
                String name = header.get(i).toLowerCase();
                if (avoid < 0 && has(name, "비권장", "혼용", "금지", "avoid")) avoid = i;
                else if (english < 0 && has(name, "영어", "영문", "코드", "english", "code")) english = i;
                else if (description < 0 && has(name, "설명", "의미", "정의", "description", "definition")) description = i;
                else if (korean < 0 && has(name, "한국어", "한글", "용어", "korean", "term")) korean = i;
            }
            return korean < 0 || english < 0 ? null
                    : new Columns(korean, english, description, avoid, header.size());
        }

        private static boolean has(String name, String... keywords) {
            for (String keyword : keywords) if (name.contains(keyword)) return true;
            return false;
        }
    }

    public static List<Term> parse(String markdown) {
        List<Term> terms = new ArrayList<>();
        String[] lines = markdown.split("\n", -1);
        for (int i = 0; i + 1 < lines.length; i++) {
            Columns columns = columnsAt(lines, i);
            if (columns == null) continue;
            int row = i + 2;
            for (; row < lines.length && isRow(lines[row]); row++) {
                List<String> cells = cells(lines[row]);
                String korean = cell(cells, columns.korean);
                String english = cell(cells, columns.english);
                if (korean.isEmpty() || english.isEmpty()) continue;
                terms.add(new Term(korean, english, cell(cells, columns.description), cell(cells, columns.avoid), row));
            }
            i = row - 1;
        }
        return terms;
    }

    /** 첫 번째 용어 표의 끝에 용어를 추가한다. 용어 표가 없으면 문서 끝에 새 표를 만든다. */
    public static String append(String markdown, List<Term> newTerms) {
        if (newTerms.isEmpty()) return markdown;
        String[] lines = markdown.split("\n", -1);
        for (int i = 0; i + 1 < lines.length; i++) {
            Columns columns = columnsAt(lines, i);
            if (columns == null) continue;
            int end = i + 2;
            while (end < lines.length && isRow(lines[end])) end++;
            boolean codeStyle = end > i + 2 && rawCell(lines[i + 2], columns.english).startsWith("`");

            List<String> result = new ArrayList<>(List.of(lines).subList(0, end));
            for (Term term : newTerms) result.add(row(term, columns, codeStyle));
            result.addAll(List.of(lines).subList(end, lines.length));
            return String.join("\n", result);
        }
        StringBuilder result = new StringBuilder(markdown.stripTrailing());
        if (!result.isEmpty()) result.append("\n\n");
        result.append(NEW_TABLE);
        Columns columns = new Columns(0, 1, 2, -1, 3);
        for (Term term : newTerms) result.append(row(term, columns, false)).append('\n');
        return result.toString();
    }

    private static Columns columnsAt(String[] lines, int index) {
        if (!isRow(lines[index]) || !lines[index + 1].strip().matches("\\|?[\\s:|-]*-[\\s:|-]*")
                || !lines[index + 1].contains("|")) return null;
        return Columns.of(cells(lines[index]));
    }

    private static boolean isRow(String line) {
        return line.strip().startsWith("|");
    }

    private static String row(Term term, Columns columns, boolean codeStyle) {
        String[] cells = new String[columns.size];
        java.util.Arrays.fill(cells, "");
        cells[columns.korean] = escape(term.korean());
        cells[columns.english] = codeStyle ? "`" + escape(term.english()) + "`" : escape(term.english());
        if (columns.description >= 0) cells[columns.description] = escape(term.description());
        if (columns.avoid >= 0) cells[columns.avoid] = escape(term.avoid());
        return "| " + String.join(" | ", cells) + " |";
    }

    private static String escape(String text) {
        return text.replaceAll("\\s+", " ").replace("|", "\\|").strip();
    }

    private static List<String> rawCells(String line) {
        String row = line.strip().substring(1);
        List<String> cells = new ArrayList<>(List.of(row.split("(?<!\\\\)\\|", -1)));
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

    private static String cell(List<String> cells, int index) {
        return index >= 0 && index < cells.size() ? cells.get(index) : "";
    }
}
