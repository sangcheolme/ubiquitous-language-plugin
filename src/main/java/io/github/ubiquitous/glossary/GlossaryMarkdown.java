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

/** Reads and edits a glossary written as Markdown tables. Everything outside the edited row stays as it is. */
public final class GlossaryMarkdown {

    /**
     * Roles of columns. Whatever the title in the file is, such as '한국어', 'Term' or '用語', a column with the same role
     * is called by this name.
     */
    public static final String TERM = "@term";
    public static final String CODE = "@code";
    public static final String DESCRIPTION = "@description";
    /** The kind of term, such as entity, attribute or action. Used only when the table has it. */
    public static final String TYPE = "@type";
    /** A short form agreed by the team, such as qty for Quantity. Used only when the table has it. */
    public static final String ABBREVIATION = "@abbreviation";
    /** The columns shown even when the table does not have them. */
    public static final List<String> ROLES = List.of(TERM, CODE, DESCRIPTION);
    /** With one of these types, an entry is not a business term but a verb the team agreed to use in method names. */
    private static final Set<String> VERBS = Set.of("동사", "verb", "verbs", "動詞", "动词", "verbe", "verbo");
    private static final List<String> ALL_ROLES = List.of(TERM, CODE, DESCRIPTION, TYPE, ABBREVIATION);

    /**
     * The names of all languages but English, each written in that language, in English and in Korean (Deutsch, German,
     * 독일어).
     */
    private static final Set<String> PLAIN_TERMS = Set.of("name", "word", "concept", "item", "이름", "단어", "개념", "항목", "名前", "単語", "概念", "名称",
            "名稱", "nom", "mot", "wort", "nombre", "palabra", "concepto", "nome", "palavra", "conceito", "parola", "concetto", "название",
            "слово", "понятие", "имя", "begrip", "naam", "woord", "nazwa", "słowo");
    private static final Set<String> LANGUAGES = languages();
    /** Emphasis or code marks around a whole cell. */
    private static final Pattern DECORATED = Pattern.compile("(\\*\\*`|\\*\\*|`)([^`*]+)(`\\*\\*|\\*\\*|`)");

    /** The mark for a line break inside a table cell. */
    private static final Pattern BREAK = Pattern.compile("\\s*<br\\s*/?>\\s*", Pattern.CASE_INSENSITIVE);

    private static final Pattern FENCE = Pattern.compile("^ {0,3}(`{3,}|~{3,})");
    private static final Pattern COMMENT = Pattern.compile("^ {0,3}<!--");
    /** A table row does not have to start with |, but a quote, heading, list item or indented code is not a row. */
    private static final Pattern BARE_ROW = Pattern.compile("^ {0,3}(?![>#<\\s]|[-*+]\\s|\\d+[.)]\\s|`{3}|~{3}).*(?<!\\\\)\\|.*");

    private GlossaryMarkdown() {
    }

    /**
     * One glossary table. {@code names} holds the role or title of each column in order, and {@code titles} the titles
     * in the file. {@code end} is the line after the last row.
     */
    private record Table(int header, int end, List<String> names, List<String> titles) {

        int index(String name) {
            return names.indexOf(name);
        }

        /** Whether the title of the term says so, unlike Name, which other tables have too. */
        boolean isClear() {
            return !isPlainTerm(titles.get(index(TERM)));
        }
    }

    /** A value to write into one cell. */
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
            for (Locale in : List.of(language, Locale.ENGLISH, Locale.KOREAN))
                names.add(language.getDisplayLanguage(in).toLowerCase(Locale.ROOT));
        }
        return names;
    }

    /**
     * A column that can hold several lines, such as the description. Names and types must be a single line so that they
     * can be compared.
     */
    public static boolean isMultiline(String column) {
        return !Set.of(TERM, CODE, TYPE, ABBREVIATION).contains(column);
    }

    /** For places without line breaks, such as a table cell or a line sent to the AI. */
    public static String oneLine(String text) {
        return text.replaceAll("\\s+", " ").strip();
    }

    /** Replaces titles with their role when it can be recognized, however they are worded. */
    public static List<String> columnNames(List<String> header) {
        List<String> names = new ArrayList<>();
        for (String title : header) {
            String name = title.toLowerCase(Locale.ROOT);
            // Keeps a column such as '비권장 용어' (discouraged term) from being read as the term or the code name
            if (has(name, "비권장", "혼용", "금지", "avoid", "非推奨", "禁止", "避免", "vermeiden", "éviter", "evitar",
                    "избегать", "не использовать", "vermijden", "unikać")) names.add(title);
            // Checked first so that '영문 축약어' (English abbreviation) and '용어 분류' (term type) are not read as the code
            // name or the term
            else if (!names.contains(ABBREVIATION) && has(name, "약어", "줄임말", "abbreviation", "abbr", "acronym",
                    "略語", "略称", "缩写", "縮寫", "abkürzung", "abréviation", "abreviatura",
                    "abreviação", "sigla", "abbreviazione", "сокращение", "аббревиатура", "afkorting", "skrót")) names.add(ABBREVIATION);
            else if (!names.contains(TYPE) && has(name, "분류", "유형", "구분", "type", "category", "分類", "種別", "分类", "类型",
                    "kategorie", "catégorie", "categoría",
                    "categoria", "tipo", "тип", "категория", "categorie", "kategoria")) names.add(TYPE);
            else if (!names.contains(CODE) && has(name, "영어", "영문", "코드", "english", "code", "identifier",
                    "英語", "英文", "英语", "コード", "代码", "代碼", "englisch", "anglais", "inglés",
                    "código", "codigo", "inglês", "codice", "inglese", "код", "английск", "engels", "angielsk", "kod")) names.add(CODE);
            else if (!names.contains(DESCRIPTION) && has(name, "설명", "의미", "정의", "description", "definition", "meaning",
                    "説明", "意味", "定義", "说明", "含义", "定义", "beschreibung", "bedeutung", "définition", "descripción",
                    "definición", "significado", "descrição", "descricao", "definição", "descrizione", "definizione", "significato",
                    "описание", "определение", "значение", "beschrijving", "omschrijving", "definitie", "betekenis", "opis",
                    "definicja", "znaczenie")) names.add(DESCRIPTION);
            else if (!names.contains(TERM) && (LANGUAGES.contains(name) || name.equals("명칭")
                    || has(name, "한국어", "한글", "용어", "korean", "term",
                    "用語", "术语", "術語", "用语", "begriff", "término", "термин", "pojęcie"))) names.add(TERM);
            else names.add(title);
        }
        // These titles describe a kind of name, so they count only when no title is clearer
        for (int i = 0; i < names.size() && !names.contains(CODE); i++) {
            String name = names.get(i).toLowerCase(Locale.ROOT);
            if (has(name, "물리명", "물리 이름", "클래스명", "클래스 이름", "변수명", "변수 이름", "필드명", "메서드명", "식별자", "physical name",
                    "class name", "classname", "variable name", "field name", "method name", "symbol", "物理名", "クラス名", "変数名", "类名", "变量名")
                    || Set.of("class", "variable", "클래스", "변수").contains(name)) names.set(i, CODE);
        }
        for (int i = 0; i < names.size() && !names.contains(TERM); i++) {
            if (has(names.get(i).toLowerCase(Locale.ROOT), "논리명", "논리 이름", "국문", "logical name", "business name",
                    "論理名")) names.set(i, TERM);
        }
        // Any table can have a column such as Name, so it is the term only when no other column is
        for (int i = 0; i < names.size() && !names.contains(TERM); i++) if (isPlainTerm(names.get(i))) names.set(i, TERM);
        return names;
    }

    /** A title that is also common in tables that are not a glossary. */
    public static boolean isPlainTerm(String title) {
        return PLAIN_TERMS.contains(title.strip().toLowerCase(Locale.ROOT));
    }

    private static boolean has(String name, String... keywords) {
        for (String keyword : keywords) if (name.contains(keyword)) return true;
        return false;
    }

    /** The lines that are inside a code block or an HTML comment. */
    static boolean[] hidden(String[] lines) {
        boolean[] hidden = new boolean[lines.length];
        String fence = null;
        boolean comment = false;
        for (int i = 0; i < lines.length; i++) {
            if (fence == null && (comment || COMMENT.matcher(lines[i]).find())) {
                hidden[i] = true;
                comment = !lines[i].contains("-->");
                continue;
            }
            Matcher mark = FENCE.matcher(lines[i]);
            if (mark.find()) {
                if (fence == null) fence = mark.group(1);
                else if (mark.group(1).startsWith(fence) && lines[i].strip().equals(mark.group(1))) fence = null;
            }
            hidden[i] = fence != null;
        }
        return hidden;
    }

    /** The header line of the first glossary table, or -1. */
    static int firstTable(String markdown) {
        List<Table> tables = tables(lines(markdown));
        return tables.isEmpty() ? -1 : tables.getFirst().header;
    }

    public static boolean hasTable(String markdown) {
        return firstTable(markdown) >= 0;
    }

    private static List<Table> tables(String[] lines) {
        List<Table> tables = new ArrayList<>();
        // A table inside a code block is an example, and one inside a comment is not in use
        boolean[] hidden = hidden(lines);
        for (int i = 0; i + 1 < lines.length; i++) {
            if (hidden[i] || !isRow(lines[i]) || !lines[i + 1].contains("|")
                    || !lines[i + 1].strip().matches("\\|?[\\s:|-]*-[\\s:|-]*")) continue;
            List<String> titles = cells(lines[i]), names = columnNames(titles);
            // Without a leading |, a sentence can look like a header, so the number of columns must match too
            if (!lines[i].strip().startsWith("|") && titles.size() != cells(lines[i + 1]).size()) continue;
            int end = i + 2;
            while (end < lines.length && !hidden[end] && isRow(lines[end])) end++;
            if (!isGlossary(names, lines, i + 2, end)) continue;
            tables.add(new Table(i, end, names, titles));
            i = end - 1;
        }
        // A table with a column such as Name can be about something else, for example team members or country codes. Next to
        // a clear glossary it counts only when it has a code name
        if (tables.size() < 2) return tables;
        boolean clear = tables.stream().anyMatch(Table::isClear);
        List<Table> glossary = tables.stream().filter(table -> {
            if (table.isClear()) return true;
            if (table.index(CODE) < 0) return !clear;
            List<String> codes = Arrays.stream(lines, table.header + 2, table.end).map(GlossaryMarkdown::cells)
                    .map(cells -> table.index(CODE) < cells.size() ? cells.get(table.index(CODE)) : "")
                    .filter(code -> !code.isEmpty()).toList();
            return codes.isEmpty() ? !clear : codes.stream().anyMatch(GlossaryMarkdown::isCodeName);
        }).toList();
        // An empty glossary would hide a wrong guess
        return glossary.isEmpty() ? tables : glossary;
    }

    /** Whether a value can be a name in code, such as Order or IN_STOCK, and not data such as KR, 404 or E1001. */
    private static boolean isCodeName(String code) {
        return code.matches("(?=.*[a-z])[\\p{L}_$].{2,}|[A-Z]{4,}|[A-Z]+(?:_[A-Z]+)+");
    }

    /** The table that gets new terms: the first with a clear title, or else the first. */
    private static Table main(List<Table> tables) {
        return tables.stream().filter(Table::isClear).findFirst().orElse(tables.getFirst());
    }

    /**
     * Without a code name column, a table counts as a glossary only if it has English terms from which code names can
     * be made. A table that has no rows yet counts too.
     */
    private static boolean isGlossary(List<String> names, String[] lines, int from, int end) {
        if (!names.contains(TERM)) return false;
        if (names.contains(CODE)) return true;
        if (!names.contains(DESCRIPTION)) return false;
        int term = names.indexOf(TERM);
        return from == end || Arrays.stream(lines, from, end).map(GlossaryMarkdown::cells)
                .anyMatch(cells -> term < cells.size() && !Term.codeOf(cells.get(term)).isEmpty());
    }

    /** Column titles to show: the ones in the file, or the default for a column the file does not have. */
    public static Map<String, String> titles(String markdown) {
        List<Table> tables = tables(lines(markdown));
        Map<String, String> titles = new LinkedHashMap<>();
        for (String role : ALL_ROLES) titles.put(role, defaultTitle(tables, role));
        List<Table> last = new ArrayList<>(tables.reversed());
        // The titles of the main table win
        if (!tables.isEmpty()) last.add(main(tables));
        for (Table table : last) {
            for (String role : ALL_ROLES) if (table.index(role) >= 0) titles.put(role, table.titles.get(table.index(role)));
        }
        return titles;
    }

    /** The title of a new column follows the language of the titles already in the file. */
    private static String defaultTitle(List<Table> tables, String role) {
        boolean korean = tables.isEmpty() ? Texts.korean()
                : tables.stream().flatMap(table -> table.titles.stream()).anyMatch(title -> title.matches(".*[가-힣].*"));
        return Texts.in(korean ? "ko" : "en", "column." + role.substring(1));
    }

    /**
     * The columns of a new table. Code names can be made from English terms, so that column is added only when a code
     * name differs.
     */
    private static List<String> newColumns() {
        return Texts.korean() ? List.of(TYPE, TERM, CODE, DESCRIPTION) : List.of(TYPE, TERM, DESCRIPTION);
    }

    private static String newTable() {
        return row(newColumns().stream().map(role -> defaultTitle(List.of(), role)).toList()) + "\n|"
                + "---|".repeat(newColumns().size()) + "\n";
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

    /**
     * The number of glossary rows that {@link #parse} left out because the term or the code name is unknown. Empty rows
     * are not counted.
     */
    public static int unread(String markdown) {
        String[] lines = lines(markdown);
        long rows = tables(lines).stream().flatMap(table -> Arrays.stream(lines, table.header + 2, table.end))
                .filter(line -> cells(line).stream().anyMatch(cell -> !cell.isEmpty())).count();
        return (int) rows - parse(markdown).size();
    }

    /**
     * The columns of all glossary tables combined. The three default columns are included even when no table has them.
     */
    public static List<String> columns(String markdown) {
        List<Table> tables = tables(lines(markdown));
        List<String> first = tables.isEmpty() ? newColumns() : main(tables).names;
        Set<String> columns = new LinkedHashSet<>();
        // If the file has the type first, show it first too
        if (first.contains(TYPE) && first.indexOf(TYPE) < first.indexOf(TERM)) columns.add(TYPE);
        columns.addAll(ROLES);
        for (Table table : tables) columns.addAll(table.names);
        columns.remove("");
        return List.copyOf(columns);
    }

    /**
     * The columns of the main glossary table that a new term can fill in. The code name is included even when the
     * table has no such column.
     */
    public static List<String> newTermColumns(String markdown) {
        List<Table> tables = tables(lines(markdown));
        List<String> names = tables.isEmpty() ? newColumns() : main(tables).names;
        Set<String> columns = new LinkedHashSet<>();
        for (String name : names) {
            if (!name.isEmpty()) columns.add(name);
            if (name.equals(TERM) && !names.contains(CODE)) columns.add(CODE);
        }
        return List.copyOf(columns);
    }

    /** Adds terms at the end of the main glossary table. Without one, creates a table at the end of the document. */
    public static String append(String markdown, List<Term> newTerms) {
        if (newTerms.isEmpty()) return markdown;
        String[] lines = lines(markdown);
        List<Table> tables = tables(lines);
        if (tables.isEmpty()) {
            return append(NamingRules.beforeNewTable(markdown) + newTable(), newTerms);
        }
        Table table = main(tables);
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

    /** Edits a single cell. Throws an exception when the table with this row does not have the column. */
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
                throw new IllegalArgumentException(Texts.get("error.no.column", ALL_ROLES.contains(edit.column)
                        ? defaultTitle(tables, edit.column) : edit.column));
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

    /** Edits and adds several terms at once. Missing columns are added to the tables first. */
    public static String merge(String markdown, List<Edit> changes, List<Term> newTerms) {
        String[] lines = lines(markdown);
        List<Table> tables = tables(lines);
        List<Edit> edits = new ArrayList<>(changes);
        for (Edit edit : changes) {
            // If the code name can no longer be made from the English term, write down the one used so far
            Table table = tableAt(tables, edit.line);
            if (!edit.column.equals(TERM) || table.index(CODE) >= 0 || !Term.codeOf(edit.value).isEmpty()
                    || changes.stream().anyMatch(other -> other.line == edit.line && other.column.equals(CODE))) continue;
            edits.add(new Edit(edit.line, CODE, Term.codeOf(cells(lines[edit.line]).get(table.index(TERM)))));
        }
        Set<String> missing = new LinkedHashSet<>();
        for (Edit edit : edits) if (tableAt(tables, edit.line).index(edit.column) < 0) missing.add(edit.column);
        List<String> target = tables.isEmpty() ? newColumns() : main(tables).names;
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

    /** Adds a column to every glossary table so that any term can have a value. Skips tables that already have it. */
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

    /**
     * Removes all glossary tables and puts {@code intro} and a new table in place of the first, or at the end of the
     * document when there was none. The first of {@code rows} is the header.
     */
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

    /**
     * A value for checking whether the glossary tables changed. Ignores the spaces an editor changes when aligning
     * cells.
     */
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

    /**
     * All rows of the first glossary table. Formatting marks are kept, and every row gets as many cells as the header.
     */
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
        return line.strip().startsWith("|") || BARE_ROW.matcher(line).matches();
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
