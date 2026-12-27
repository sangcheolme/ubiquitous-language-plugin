package io.github.ubiquitous.exchange;

import io.github.ubiquitous.Texts;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 확장자에 맞는 형식으로 표를 읽고 쓴다. */
public final class TermFiles {

    public static final String[] EXTENSIONS = {"xlsx", "csv", "tsv"};
    private static final long MAX_SIZE = 20_000_000;

    private TermFiles() {
    }

    public static List<Sheet> read(Path file) throws IOException {
        if (Files.size(file) > MAX_SIZE) throw new IOException(Texts.get("file.large"));
        byte[] bytes = Files.readAllBytes(file);
        return switch (extension(file)) {
            case "xlsx" -> Xlsx.read(bytes);
            case "csv", "tsv" -> {
                List<List<String>> rows = parseCsv(decode(bytes));
                rows.forEach(row -> row.replaceAll(TermFiles::unguard));
                yield rows.isEmpty() ? List.of() : List.of(new Sheet(file.getFileName().toString(), rows));
            }
            default -> throw new IOException(Texts.get("file.type.read"));
        };
    }

    public static void write(Path file, Sheet sheet) throws IOException {
        switch (extension(file)) {
            case "xlsx" -> Files.write(file, Xlsx.write(sheet));
            // BOM이 없으면 엑셀이 한글을 깨뜨린다
            case "csv" -> Files.writeString(file, "\uFEFF" + formatCsv(sheet.rows()));
            default -> throw new IOException(Texts.get("file.type.write"));
        }
    }

    private static String extension(Path file) {
        String name = file.getFileName().toString();
        return name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    }

    /** 한국어 Windows의 엑셀은 CSV를 MS949로 저장하므로, UTF-8로 읽을 수 없으면 MS949로 읽는다. */
    static String decode(byte[] bytes) {
        String text;
        if (bytes.length >= 2 && (bytes[0] == (byte) 0xFF && bytes[1] == (byte) 0xFE
                || bytes[0] == (byte) 0xFE && bytes[1] == (byte) 0xFF)) {
            text = new String(bytes, StandardCharsets.UTF_16);
        } else {
            try {
                text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            } catch (CharacterCodingException e) {
                text = new String(bytes, Charset.forName("MS949"));
            }
        }
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
    }

    static List<List<String>> parseCsv(String text) {
        char separator = separator(text);
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c != '"') cell.append(c);
                else if (i + 1 < text.length() && text.charAt(i + 1) == '"') cell.append(text.charAt(++i));
                else quoted = false;
            } else if (c == '"' && cell.isEmpty()) {
                quoted = true;
            } else if (c == separator) {
                row.add(cell.toString());
                cell.setLength(0);
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                row.add(cell.toString());
                cell.setLength(0);
                rows.add(row);
                row = new ArrayList<>();
            } else {
                cell.append(c);
            }
        }
        if (!cell.isEmpty() || !row.isEmpty()) {
            row.add(cell.toString());
            rows.add(row);
        }
        while (!rows.isEmpty() && rows.getLast().stream().allMatch(String::isBlank)) rows.removeLast();
        return rows;
    }

    /** 내용이 있는 첫 줄에서 가장 많이 나온 구분자를 쓴다. */
    private static char separator(String text) {
        String line = text.lines().filter(each -> !each.isBlank()).findFirst().orElse("");
        char best = ',';
        long most = 0;
        for (char candidate : new char[]{',', '\t', ';'}) {
            long count = line.chars().filter(c -> c == candidate).count();
            if (count > most) {
                best = candidate;
                most = count;
            }
        }
        return best;
    }

    /**
     * 엑셀은 =, +, -, @로 시작하는 칸을 수식으로 실행한다. 앞에 '를 붙여 글자로 보이게 하고, 다시 읽을 때 {@link #unguard}로 뗀다.
     * 원래 '로 시작하던 값도 하나를 더 붙여 구별한다.
     */
    private static String guard(String cell) {
        return cell.matches("(?s)'*[=+\\-@\t\r].*") ? "'" + cell : cell;
    }

    private static String unguard(String cell) {
        return cell.matches("(?s)'+[=+\\-@\t\r].*") ? cell.substring(1) : cell;
    }

    static String formatCsv(List<List<String>> rows) {
        StringBuilder text = new StringBuilder();
        for (List<String> row : rows) {
            text.append(String.join(",", row.stream().map(TermFiles::guard).map(cell -> cell.matches("(?s).*[\",\\n\\r].*|\\s.*|.*\\s")
                    ? "\"" + cell.replace("\"", "\"\"") + "\"" : cell).toList())).append("\r\n");
        }
        return text.toString();
    }
}
