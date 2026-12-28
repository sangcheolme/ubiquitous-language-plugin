package io.github.ubiquitous.source.confluence;

import io.github.ubiquitous.Texts;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * One table in the storage format of a Confluence page, which is XML mixed with macros. To leave every other character
 * of the page unchanged, it is not rebuilt; only the positions to edit are remembered.
 */
record StorageTable(String id, List<Row> rows, int columnsEnd) {

    /** {@code end} is the position after the row, and {@code cellsEnd} the position after its last cell. */
    record Row(List<Cell> cells, int start, int cellsEnd, int end) {
    }

    /**
     * {@code open} is the start tag. The content is between {@code from} and {@code to}, and the whole cell between
     * {@code start} and {@code end}.
     */
    record Cell(String tag, String open, String text, boolean merged, int start, int from, int to, int end) {
    }

    /** Replaces what is between {@code start} and {@code end} with {@code text}. */
    record Edit(int start, int end, String text) {
    }

    /** One tag. Text is stored as text nodes in {@code children}, with an empty {@code name}. */
    private static final class Node {
        final String name, attributes;
        final int start, from;
        final List<Node> children = new ArrayList<>();
        int to, end;
        String text = "";

        Node(String name, String attributes, int start, int from) {
            this.name = name;
            this.attributes = attributes;
            this.start = start;
            this.from = from;
        }

        String attribute(String key) {
            Matcher matcher = Pattern.compile("(?:^|\\s)" + Pattern.quote(key) + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')").matcher(attributes);
            return !matcher.find() ? "" : decode(matcher.group(1) != null ? matcher.group(1) : matcher.group(2));
        }
    }

    private static final Pattern TOKEN = Pattern.compile("<!--.*?-->|<!\\[CDATA\\[(?<data>.*?)]]>"
            + "|<(?<close>/?)(?<name>[A-Za-z][\\w:.-]*)(?<attributes>(?:[^>\"'/]++|\"[^\"]*+\"|'[^']*+'|/(?!>))*+)(?<empty>/?)>",
            Pattern.DOTALL);
    private static final Pattern ENTITY = Pattern.compile("&(#x[0-9A-Fa-f]{1,6}|#[0-9]{1,7}|[A-Za-z][A-Za-z0-9]*);");
    private static final List<String> BLOCKS = List.of("p", "div", "li", "br", "tr", "h1", "h2", "h3", "h4", "h5", "h6", "pre",
            "blockquote");
    private static final Properties ENTITIES = entities();

    /** Leaves out tables inside a cell of another table. */
    static List<StorageTable> parse(String storage) throws IOException {
        List<StorageTable> tables = new ArrayList<>();
        collect(tree(storage), storage, tables);
        return tables;
    }

    private static void collect(Node node, String storage, List<StorageTable> tables) {
        if (node.name.equals("table")) tables.add(table(node, storage));
        else for (Node child : node.children) collect(child, storage, tables);
    }

    private static StorageTable table(Node table, String storage) {
        List<Row> rows = new ArrayList<>();
        int columnsEnd = -1;
        for (Node part : table.children) {
            if (part.name.equals("colgroup") && part.to > part.from) columnsEnd = part.to;
            for (Node row : part.name.equals("tr") ? List.of(part) : part.children) {
                if (!row.name.equals("tr")) continue;
                List<Cell> cells = new ArrayList<>();
                for (Node cell : row.children) {
                    if (!cell.name.equals("td") && !cell.name.equals("th")) continue;
                    cells.add(new Cell(cell.name, storage.substring(cell.start, cell.from), text(cell),
                            merged(cell.attribute("rowspan")) || merged(cell.attribute("colspan")), cell.start, cell.from, cell.to,
                            cell.end));
                }
                rows.add(new Row(cells, row.start, row.to, row.end));
            }
        }
        return new StorageTable(table.attribute("ac:local-id"), rows, columnsEnd);
    }

    private static boolean merged(String span) {
        return !span.isBlank() && !span.strip().equals("1");
    }

    private static Node tree(String storage) throws IOException {
        Node root = new Node("root", "", 0, 0);
        Deque<Node> open = new ArrayDeque<>(List.of(root));
        Matcher matcher = TOKEN.matcher(storage);
        int last = 0;
        while (matcher.find()) {
            // Line breaks only format the markup
            addText(open.peek(), decode(storage.substring(last, matcher.start())).replaceAll("[ \\t\\r\\n]+", " "));
            last = matcher.end();
            if (matcher.group("data") != null) {
                addText(open.peek(), matcher.group("data"));
            } else if (matcher.group("name") != null && !matcher.group("close").isEmpty()) {
                Node node = open.pop();
                if (!node.name.equals(matcher.group("name")) || node == root) throw new IOException(Texts.get("confluence.unreadable"));
                node.to = matcher.start();
                node.end = matcher.end();
            } else if (matcher.group("name") != null) {
                Node node = new Node(matcher.group("name"), matcher.group("attributes"), matcher.start(), matcher.end());
                node.to = node.end = matcher.end();
                open.peek().children.add(node);
                if (matcher.group("empty").isEmpty()) open.push(node);
            }
        }
        if (open.size() != 1) throw new IOException(Texts.get("confluence.unreadable"));
        return root;
    }

    private static void addText(Node parent, String text) {
        if (text.isEmpty()) return;
        Node node = new Node("", "", 0, 0);
        node.text = text;
        parent.children.add(node);
    }

    /** The visible text of a cell. Paragraphs and line breaks become new lines. */
    private static String text(Node cell) {
        StringBuilder text = new StringBuilder();
        append(cell, "", text);
        return text.toString().lines().map(String::strip).filter(line -> !line.isEmpty()).collect(Collectors.joining("\n"));
    }

    private static void append(Node node, String macro, StringBuilder text) {
        boolean block = BLOCKS.contains(node.name);
        switch (node.name) {
            // Macro parameters are not visible. Only the title of a status macro is shown as text
            case "ac:parameter" -> {
                if (!macro.equals("status") || !node.attribute("ac:name").equals("title")) return;
            }
            case "ac:structured-macro" -> macro = node.attribute("ac:name");
            // A link without its own text shows the title of the page
            case "ri:page" -> text.append(node.attribute("ri:content-title"));
            case "time" -> text.append(node.attribute("datetime"));
            default -> { }
        }
        if (block) text.append('\n');
        text.append(node.text);
        boolean labeled = node.name.equals("ac:link") && node.children.stream().anyMatch(child -> child.name.endsWith("link-body"));
        for (Node child : node.children) if (!labeled || !child.name.startsWith("ri:")) append(child, macro, text);
        if (block) text.append('\n');
    }

    private static String decode(String text) {
        return ENTITY.matcher(text).replaceAll(match -> {
            String name = match.group(1);
            try {
                int code = name.startsWith("#x") ? Integer.parseInt(name.substring(2), 16) : name.startsWith("#")
                        ? Integer.parseInt(name.substring(1))
                        : Integer.parseInt(ENTITIES.getProperty(name, "-1"));
                // Non-breaking spaces are invisible and get in the way when comparing names
                return Matcher.quoteReplacement(code == 0xA0 ? " " : Character.isValidCodePoint(code)
                        ? Character.toString(code) : match.group());
            } catch (NumberFormatException e) {
                return Matcher.quoteReplacement(match.group());
            }
        }).replace('\u00A0', ' ');
    }

    private static Properties entities() {
        Properties entities = new Properties();
        try (InputStream file = StorageTable.class.getResourceAsStream("/entities.properties")) {
            entities.load(new InputStreamReader(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return entities;
    }

    /** Replaces only the content and keeps attributes such as the cell color. */
    static Edit replace(Cell cell, String value) {
        String open = cell.open.endsWith("/>") ? cell.open.substring(0, cell.open.length() - 2).stripTrailing() + ">" : cell.open;
        return new Edit(cell.start, cell.end, open + content(value) + "</" + cell.tag + ">");
    }

    static String cell(String tag, String value) {
        return "<" + tag + ">" + content(value) + "</" + tag + ">";
    }

    private static String content(String value) {
        if (value.isBlank()) return "<p />";
        return value.strip().lines().map(line -> "<p>" + line.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;") + "</p>")
                .collect(Collectors.joining());
    }

    /** Replacing from the front would shift later positions, so this goes from the back. */
    static String apply(String storage, List<Edit> edits) {
        StringBuilder result = new StringBuilder(storage);
        for (Edit edit : edits.stream().sorted(Comparator.comparingInt(Edit::start).reversed()).toList()) {
            result.replace(edit.start, edit.end, edit.text);
        }
        return result.toString();
    }
}
