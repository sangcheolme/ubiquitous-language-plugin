package io.github.ubiquitous.glossary;

import io.github.ubiquitous.Texts;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 마크다운 표로 작성한 용어 사전을 읽고 고친다. 고치는 행 외의 내용은 그대로 둔다. */
public final class GlossaryMarkdown {

    /** 열의 역할. 파일의 열 제목이 '한국어', 'Term', '用語'처럼 달라도 역할이 같으면 이 이름으로 부른다. */
    public static final String TERM = "@term";
    public static final String CODE = "@code";
    public static final String DESCRIPTION = "@description";
    /** 엔티티, 속성, 행위 같은 용어의 종류. 표에 있을 때만 쓴다. */
    public static final String TYPE = "@type";
    /** Quantity의 qty처럼 팀이 정한 줄임말. 표에 있을 때만 쓴다. */
    public static final String ABBREVIATION = "@abbreviation";
    /** 표에 없어도 화면에 보여 주는 기본 열. */
    public static final List<String> ROLES = List.of(TERM, CODE, DESCRIPTION);
    /** 분류가 이 말이면 업무 용어가 아니라 팀이 메서드 이름에 쓰기로 정한 동사다. */
    private static final Set<String> VERBS = Set.of("동사", "verb", "verbs", "動詞", "动词", "verbe", "verbo");
    private static final List<String> ALL_ROLES = List.of(TERM, CODE, DESCRIPTION, TYPE, ABBREVIATION);

    /** 영어를 뺀 모든 언어의 이름. 그 언어, 영어, 한국어로 적은 이름(Deutsch, German, 독일어)을 모두 넣는다. */
    private static final Set<String> LANGUAGES = languages();
    /** 셀 전체를 감싼 강조와 코드 표시. */
    private static final Pattern DECORATED = Pattern.compile("(\\*\\*`|\\*\\*|`)([^`*]+)(`\\*\\*|\\*\\*|`)");

    /** 표의 한 칸에서 줄을 바꾸는 표시. */
    private static final Pattern BREAK = Pattern.compile("\\s*<br\\s*/?>\\s*", Pattern.CASE_INSENSITIVE);

    private static final Pattern FENCE = Pattern.compile("^ {0,3}(`{3,}|~{3,})");

    private GlossaryMarkdown() {
    }

    /** 용어 표 하나. names는 열 순서대로 적은 역할이나 제목이고, titles는 파일에 적힌 제목이다. end는 마지막 행의 다음 줄이다. */
    private record Table(int header, int end, List<String> names, List<String> titles) {

        int index(String name) {
            return names.indexOf(name);
        }
    }

    /** 한 칸에 적을 값. */
    public record Edit(int line, String column, String value) {
    }

    public static boolean isVerb(String type) {
        return VERBS.contains(type.strip().toLowerCase(Locale.ROOT));
    }

    private static Set<String> languages() {
        Set<String> names = new HashSet<>();
        for (String code : Locale.getISOLanguages()) {
            if (code.equals("en")) continue;
            Locale language = Locale.of(code);
            for (Locale in : List.of(language, Locale.ENGLISH, Locale.KOREAN)) names.add(language.getDisplayLanguage(in).toLowerCase(Locale.ROOT));
        }
        return names;
    }

    /** 설명처럼 여러 줄로 적을 수 있는 열. 이름과 분류는 한 줄이어야 비교할 수 있다. */
    public static boolean isMultiline(String column) {
        return !Set.of(TERM, CODE, TYPE, ABBREVIATION).contains(column);
    }

    /** 표의 칸이나 AI에 보내는 한 줄처럼 줄을 바꿀 수 없는 곳에 쓴다. */
    public static String oneLine(String text) {
        return text.replaceAll("\\s+", " ").strip();
    }

    /** 제목의 표현이 달라도 역할을 알 수 있으면 역할로 바꾼다. */
    public static List<String> columnNames(List<String> header) {
        List<String> names = new ArrayList<>();
        for (String title : header) {
            String name = title.toLowerCase(Locale.ROOT);
            // '비권장 용어' 같은 열을 용어나 코드 이름으로 잘못 읽지 않게 한다
            if (has(name, "비권장", "혼용", "금지", "avoid", "非推奨", "禁止", "避免", "vermeiden", "éviter", "evitar")) names.add(title);
            // '영문 축약어'와 '용어 분류'를 코드 이름이나 용어로 읽지 않도록 먼저 확인한다
            else if (!names.contains(ABBREVIATION) && has(name, "약어", "줄임말", "abbreviation", "abbr", "acronym",
                    "略語", "略称", "缩写", "縮寫", "abkürzung", "abréviation", "abreviatura")) names.add(ABBREVIATION);
            else if (!names.contains(TYPE) && has(name, "분류", "유형", "구분", "type", "category", "分類", "種別", "分类", "类型",
                    "kategorie", "catégorie", "categoría")) names.add(TYPE);
            else if (!names.contains(CODE) && has(name, "영어", "영문", "코드", "english", "code", "identifier",
                    "英語", "英文", "英语", "コード", "代码", "代碼", "englisch", "anglais", "inglés")) names.add(CODE);
            else if (!names.contains(DESCRIPTION) && has(name, "설명", "의미", "정의", "description", "definition", "meaning",
                    "説明", "意味", "定義", "说明", "含义", "定义", "beschreibung", "bedeutung", "définition", "descripción", "definición")) names.add(DESCRIPTION);
            else if (!names.contains(TERM) && (LANGUAGES.contains(name) || name.equals("명칭") || has(name, "한국어", "한글", "용어", "korean", "term",
                    "用語", "术语", "術語", "用语", "begriff", "término"))) names.add(TERM);
            else names.add(title);
        }
        return names;
    }

    private static boolean has(String name, String... keywords) {
        for (String keyword : keywords) if (name.contains(keyword)) return true;
        return false;
    }

    /** 코드 블록 안에 있는 줄. */
    static boolean[] fenced(String[] lines) {
        boolean[] fenced = new boolean[lines.length];
        String fence = null;
        for (int i = 0; i < lines.length; i++) {
            Matcher mark = FENCE.matcher(lines[i]);
            if (mark.find()) {
                if (fence == null) fence = mark.group(1);
                else if (mark.group(1).startsWith(fence) && lines[i].strip().equals(mark.group(1))) fence = null;
            }
            fenced[i] = fence != null;
        }
        return fenced;
    }

    /** 첫 번째 용어 표의 머리글이 있는 줄. 없으면 -1이다. */
    static int firstTable(String markdown) {
        List<Table> tables = tables(lines(markdown));
        return tables.isEmpty() ? -1 : tables.getFirst().header;
    }

    public static boolean hasTable(String markdown) {
        return firstTable(markdown) >= 0;
    }

    private static List<Table> tables(String[] lines) {
        List<Table> tables = new ArrayList<>();
        // 코드 블록 안의 표는 작성 예시다
        boolean[] fenced = fenced(lines);
        for (int i = 0; i + 1 < lines.length; i++) {
            if (fenced[i] || !isRow(lines[i]) || !lines[i + 1].contains("|")
                    || !lines[i + 1].strip().matches("\\|?[\\s:|-]*-[\\s:|-]*")) continue;
            List<String> titles = cells(lines[i]), names = columnNames(titles);
            int end = i + 2;
            while (end < lines.length && isRow(lines[end])) end++;
            if (!isGlossary(names, lines, i + 2, end)) continue;
            tables.add(new Table(i, end, names, titles));
            i = end - 1;
        }
        return tables;
    }

    /** 코드 이름 열이 없으면, 영어 용어가 있어 코드 이름을 만들 수 있는 표만 용어 표로 본다. 아직 행이 없는 표도 용어 표다. */
    private static boolean isGlossary(List<String> names, String[] lines, int from, int end) {
        if (!names.contains(TERM)) return false;
        if (names.contains(CODE)) return true;
        if (!names.contains(DESCRIPTION)) return false;
        int term = names.indexOf(TERM);
        return from == end || Arrays.stream(lines, from, end).map(GlossaryMarkdown::cells)
                .anyMatch(cells -> term < cells.size() && !Term.codeOf(cells.get(term)).isEmpty());
    }

    /** 화면에 보여 줄 열 제목. 파일에 적힌 제목을 쓰고, 파일에 없는 열은 기본 제목을 쓴다. */
    public static Map<String, String> titles(String markdown) {
        List<Table> tables = tables(lines(markdown));
        Map<String, String> titles = new LinkedHashMap<>();
        for (String role : ALL_ROLES) titles.put(role, defaultTitle(tables, role));
        for (Table table : tables.reversed()) {
            for (String role : ALL_ROLES) if (table.index(role) >= 0) titles.put(role, table.titles.get(table.index(role)));
        }
        return titles;
    }

    /** 새로 만드는 열의 제목은 파일에 이미 있는 제목의 언어를 따른다. */
    private static String defaultTitle(List<Table> tables, String role) {
        boolean korean = tables.isEmpty() ? Texts.korean()
                : tables.stream().flatMap(table -> table.titles.stream()).anyMatch(title -> title.matches(".*[가-힣].*"));
        return Texts.in(korean ? "ko" : "en", "column." + role.substring(1));
    }

    /** 새 표의 열. 영어 용어는 코드 이름을 만들 수 있으므로, 다르게 적을 때만 코드 이름 열을 더한다. */
    private static List<String> newColumns() {
        return Texts.korean() ? List.of(TYPE, TERM, CODE, DESCRIPTION) : List.of(TYPE, TERM, DESCRIPTION);
    }

    private static String newTable() {
        return row(newColumns().stream().map(role -> defaultTitle(List.of(), role)).toList()) + "\n|" + "---|".repeat(newColumns().size()) + "\n";
    }

    public static List<Term> parse(String markdown) {
        List<Term> terms = new ArrayList<>();
        String[] lines = lines(markdown);
        for (Table table : tables(lines)) {
            for (int row = table.header + 2; row < table.end; row++) {
                List<String> cells = cells(lines[row]);
                Map<String, String> values = new LinkedHashMap<>();
                for (int i = 0; i < table.names.size(); i++) {
                    String name = table.names.get(i), value = i < cells.size() ? cells.get(i) : "";
                    values.putIfAbsent(name, BREAK.matcher(value).replaceAll(isMultiline(name) ? "\n" : " ").strip());
                }
                String word = values.remove(TERM), code = values.remove(CODE);
                String description = values.remove(DESCRIPTION);
                values.remove("");
                Term term = new Term(word, code == null ? "" : code, description == null ? "" : description, row, values);
                if (!term.word().isEmpty() && !term.code().isEmpty()) terms.add(term);
            }
        }
        return terms;
    }

    /** 용어 표에 있지만 용어나 코드 이름을 알 수 없어 {@link #parse}가 뺀 행의 수. 빈 행은 세지 않는다. */
    public static int unread(String markdown) {
        String[] lines = lines(markdown);
        long rows = tables(lines).stream().flatMap(table -> Arrays.stream(lines, table.header + 2, table.end))
                .filter(line -> cells(line).stream().anyMatch(cell -> !cell.isEmpty())).count();
        return (int) rows - parse(markdown).size();
    }

    /** 모든 용어 표에 있는 열을 합친 목록. 기본 세 열은 표에 없어도 넣는다. */
    public static List<String> columns(String markdown) {
        List<Table> tables = tables(lines(markdown));
        List<String> first = tables.isEmpty() ? newColumns() : tables.getFirst().names;
        Set<String> columns = new LinkedHashSet<>();
        // 분류를 맨 앞에 둔 사전은 화면에서도 앞에 보여 준다
        if (first.contains(TYPE) && first.indexOf(TYPE) < first.indexOf(TERM)) columns.add(TYPE);
        columns.addAll(ROLES);
        for (Table table : tables) columns.addAll(table.names);
        columns.remove("");
        return List.copyOf(columns);
    }

    /** 새 용어에 적을 수 있는 첫 번째 용어 표의 열. 표에 코드 이름 열이 없어도 적을 수 있게 넣는다. */
    public static List<String> newTermColumns(String markdown) {
        List<Table> tables = tables(lines(markdown));
        List<String> names = tables.isEmpty() ? newColumns() : tables.getFirst().names;
        Set<String> columns = new LinkedHashSet<>();
        for (String name : names) {
            if (!name.isEmpty()) columns.add(name);
            if (name.equals(TERM) && !names.contains(CODE)) columns.add(CODE);
        }
        return List.copyOf(columns);
    }

    /** 첫 번째 용어 표의 끝에 용어를 추가한다. 용어 표가 없으면 문서 끝에 새 표를 만든다. */
    public static String append(String markdown, List<Term> newTerms) {
        if (newTerms.isEmpty()) return markdown;
        String[] lines = lines(markdown);
        List<Table> tables = tables(lines);
        if (tables.isEmpty()) {
            return append(NamingRules.beforeNewTable(markdown) + newTable(), newTerms);
        }
        Table table = tables.getFirst();
        boolean codeStyle = table.index(CODE) >= 0 && table.end > table.header + 2
                && rawCell(lines[table.header + 2], table.index(CODE)).startsWith("`");
        List<String> result = new ArrayList<>(List.of(lines));
        int at = table.end;
        for (Term term : newTerms) {
            result.add(at++, row(table.names.stream().map(name -> {
                String value = escape(name, term.get(name));
                return codeStyle && name.equals(CODE) ? "`" + value + "`" : value;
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
                throw new IllegalArgumentException(Texts.get("error.no.column", ALL_ROLES.contains(edit.column) ? defaultTitle(tables, edit.column) : edit.column));
            }
            List<String> cells = rawCells(lines[edit.line]);
            while (cells.size() < table.names.size()) cells.add("");
            Matcher decorated = DECORATED.matcher(cells.get(index));
            String text = escape(edit.column, edit.value);
            cells.set(index, decorated.matches() && !text.isEmpty() ? decorated.group(1) + text + decorated.group(3) : text);
            lines[edit.line] = row(cells);
        }
        return String.join("\n", lines);
    }

    /** 여러 용어를 한꺼번에 고치고 추가한다. 값을 적을 표에 열이 없으면 먼저 더한다. */
    public static String merge(String markdown, List<Edit> changes, List<Term> newTerms) {
        String[] lines = lines(markdown);
        List<Table> tables = tables(lines);
        List<Edit> edits = new ArrayList<>(changes);
        for (Edit edit : changes) {
            // 영어 용어로 만들던 코드 이름을 더는 만들 수 없으면 쓰던 이름을 적어 둔다
            Table table = tableAt(tables, edit.line);
            if (!edit.column.equals(TERM) || table.index(CODE) >= 0 || !Term.codeOf(edit.value).isEmpty()
                    || changes.stream().anyMatch(other -> other.line == edit.line && other.column.equals(CODE))) continue;
            edits.add(new Edit(edit.line, CODE, Term.codeOf(cells(lines[edit.line]).get(table.index(TERM)))));
        }
        Set<String> missing = new LinkedHashSet<>();
        for (Edit edit : edits) if (tableAt(tables, edit.line).index(edit.column) < 0) missing.add(edit.column);
        List<String> target = tables.isEmpty() ? newColumns() : tables.getFirst().names;
        for (Term term : newTerms) {
            if (!term.code().equals(Term.codeOf(term.word()))) missing.add(CODE);
            if (!term.description().isEmpty()) missing.add(DESCRIPTION);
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
    public static String addColumn(String markdown, String column) {
        String[] lines = lines(markdown);
        List<Table> tables = tables(lines);
        if (tables.isEmpty()) {
            return addColumn(NamingRules.beforeNewTable(markdown) + newTable(), column);
        }
        String name = escape(ALL_ROLES.contains(column) ? defaultTitle(tables, column) : column);
        for (Table table : tables) {
            List<String> header = cells(lines[table.header]);
            header.add(name.replace("\\|", "|"));
            String added = columnNames(header).getLast();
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

    /** 용어 표를 모두 지우고 첫 번째 자리에 intro와 새 표를 넣는다. 용어 표가 없으면 문서 끝에 넣는다. rows의 첫 행은 머리글이다. */
    public static String replaceTables(String markdown, String intro, List<List<String>> rows) {
        String[] lines = lines(markdown);
        List<Table> tables = tables(lines);
        List<String> table = new ArrayList<>();
        List<String> names = columnNames(rows.getFirst());
        table.add(row(rows.getFirst().stream().map(GlossaryMarkdown::escape).toList()));
        for (List<String> cells : rows.subList(1, rows.size())) {
            List<String> texts = new ArrayList<>();
            for (int i = 0; i < cells.size(); i++) texts.add(i < names.size() ? escape(names.get(i), cells.get(i)) : escape(cells.get(i)));
            table.add(row(texts));
        }
        table.add(1, row(rows.getFirst().stream().map(cell -> "---").toList()));
        String text = intro + String.join("\n", table);
        if (tables.isEmpty()) return NamingRules.beforeNewTable(markdown) + text + "\n";
        List<String> result = new ArrayList<>();
        for (int i = 0, next = 0; i < lines.length; i++) {
            if (next < tables.size() && i == tables.get(next).header) {
                if (next == 0) result.add(text);
                i = tables.get(next++).end - 1;
            } else {
                result.add(lines[i]);
            }
        }
        return String.join("\n", result);
    }

    /** 용어 표의 내용이 바뀌었는지 비교할 값. 편집기가 칸 너비를 맞추며 바꾼 공백은 무시한다. */
    public static String hash(String markdown) {
        String[] lines = lines(markdown);
        StringBuilder content = new StringBuilder();
        for (Table table : tables(lines)) {
            for (int i = table.header; i < table.end; i++) if (i != table.header + 1) content.append(rawCells(lines[i])).append('\n');
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(content.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 6);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 첫 번째 용어 표의 모든 행. 꾸밈 기호는 그대로 두고, 행마다 칸 수를 머리글에 맞춘다. */
    public static List<List<String>> rows(String markdown) {
        String[] lines = lines(markdown);
        Table table = tables(lines).getFirst();
        List<List<String>> rows = new ArrayList<>();
        for (int i = table.header; i < table.end; i++) {
            if (i == table.header + 1) continue;
            List<String> cells = rawCells(lines[i]);
            while (cells.size() < table.names.size()) cells.add("");
            cells.replaceAll(cell -> BREAK.matcher(cell.replace("\\|", "|")).replaceAll("\n").strip());
            rows.add(List.copyOf(cells.subList(0, table.names.size())));
        }
        return rows;
    }

    private static Table tableAt(List<Table> tables, int line) {
        for (Table table : tables) if (line >= table.header + 2 && line < table.end) return table;
        throw new IllegalArgumentException(Texts.get("error.not.row", line + 1));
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
        return oneLine(text).replace("|", "\\|");
    }

    private static String escape(String column, String text) {
        return isMultiline(column) ? text.strip().lines().map(GlossaryMarkdown::escape).collect(Collectors.joining("<br>")) : escape(text);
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
