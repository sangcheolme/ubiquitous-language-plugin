package io.github.ubiquitous.exchange;

import io.github.ubiquitous.Texts;
import com.intellij.openapi.util.text.StringUtil;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Reads and writes only the text of Excel files, which are zipped XML. Formulas give their stored result, and
 * formatting is ignored.
 */
final class Xlsx {

    /** Keeps a small file from filling the memory when unpacked. */
    private static final long MAX_UNPACKED = 200_000_000;
    /** The number of rows an Excel sheet can have. */
    private static final int MAX_ROWS = 1_048_576;
    /** The number of columns an Excel sheet can have. */
    private static final int MAX_COLUMNS = 16_384;
    /** A row with a single value is padded with blank cells in front, so the number of padded cells is limited too. */
    private static final int MAX_BLANKS = 5_000_000;
    private static final Pattern ESCAPED = Pattern.compile("_x([0-9A-Fa-f]{4})_");
    private static final String RELATIONS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";

    private Xlsx() {
    }

    static List<Sheet> read(byte[] bytes) throws IOException {
        Map<String, byte[]> files = unzip(bytes);
        if (!files.containsKey("xl/workbook.xml")) {
            throw new IOException(Texts.get("xlsx.not"));
        }
        try {
            Map<String, String> targets = new HashMap<>();
            XMLStreamReader relations = open(files, "xl/_rels/workbook.xml.rels");
            while (next(relations)) {
                if (!relations.getLocalName().equals("Relationship")) continue;
                String target = relations.getAttributeValue(null, "Target");
                targets.put(relations.getAttributeValue(null, "Id"), target.startsWith("/") ? target.substring(1) : "xl/" + target);
            }
            List<String> shared = files.containsKey("xl/sharedStrings.xml") ? sharedStrings(files) : List.of();
            List<Sheet> sheets = new ArrayList<>();
            XMLStreamReader workbook = open(files, "xl/workbook.xml");
            while (next(workbook)) {
                if (!workbook.getLocalName().equals("sheet")) continue;
                String target = null;
                for (int i = 0; i < workbook.getAttributeCount(); i++) {
                    // Find the file by r:id, not by the sheet number in sheetId
                    if (workbook.getAttributeLocalName(i).equals("id")) target = targets.get(workbook.getAttributeValue(i));
                }
                if (target == null || !files.containsKey(target)) continue;
                List<List<String>> rows = rows(files, target, shared);
                if (!rows.isEmpty()) sheets.add(new Sheet(workbook.getAttributeValue(null, "name"), rows));
            }
            return sheets;
        } catch (XMLStreamException | RuntimeException e) {
            throw new IOException(Texts.get("xlsx.failed", e.getMessage()), e);
        }
    }

    private static Map<String, byte[]> unzip(byte[] bytes) throws IOException {
        Map<String, byte[]> files = new HashMap<>();
        long left = MAX_UNPACKED;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                if (!entry.getName().matches("xl/.*\\.(xml|rels)")) continue;
                byte[] content = zip.readNBytes((int) left + 1);
                left -= content.length;
                if (left < 0) throw new IOException(Texts.get("xlsx.large"));
                files.put(entry.getName(), content);
            }
        }
        return files;
    }

    private static XMLStreamReader open(Map<String, byte[]> files, String name) throws XMLStreamException {
        XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        return factory.createXMLStreamReader(new ByteArrayInputStream(files.getOrDefault(name, new byte[0])));
    }

    /** Moves to the next start tag. */
    private static boolean next(XMLStreamReader xml) throws XMLStreamException {
        while (xml.hasNext()) if (xml.next() == XMLStreamConstants.START_ELEMENT) return true;
        return false;
    }

    private static List<String> sharedStrings(Map<String, byte[]> files) throws XMLStreamException {
        List<String> strings = new ArrayList<>();
        XMLStreamReader xml = open(files, "xl/sharedStrings.xml");
        while (next(xml)) if (xml.getLocalName().equals("si")) strings.add(text(xml, "si"));
        return strings;
    }

    /** Joins text split into formatted runs. Leaves out pronunciation guides (rPh) above Chinese characters. */
    private static String text(XMLStreamReader xml, String end) throws XMLStreamException {
        StringBuilder text = new StringBuilder();
        while (xml.hasNext()) {
            int event = xml.next();
            if (event == XMLStreamConstants.END_ELEMENT && xml.getLocalName().equals(end)) break;
            if (event != XMLStreamConstants.START_ELEMENT) continue;
            if (xml.getLocalName().equals("t")) text.append(xml.getElementText());
            else if (xml.getLocalName().equals("rPh")) text(xml, "rPh");
        }
        return ESCAPED.matcher(text).replaceAll(match ->
                Matcher.quoteReplacement(String.valueOf((char) Integer.parseInt(match.group(1), 16))));
    }

    private static List<List<String>> rows(Map<String, byte[]> files, String name, List<String> shared) throws XMLStreamException {
        List<List<String>> rows = new ArrayList<>();
        int row = -1, column = -1, blanks = 0;
        String type = "";
        XMLStreamReader xml = open(files, name);
        while (next(xml)) {
            switch (xml.getLocalName()) {
                case "row" -> {
                    // Empty rows may be missing from the file, so follow the row number
                    String number = xml.getAttributeValue(null, "r");
                    row = number == null ? row + 1 : Integer.parseInt(number) - 1;
                    if (row < 0 || row >= MAX_ROWS) throw new IllegalArgumentException("row " + number);
                    column = -1;
                }
                case "c" -> {
                    // Empty cells are missing from the file, so find the position from an address such as B3
                    String address = xml.getAttributeValue(null, "r");
                    int before = column;
                    column = address == null ? column + 1 : column(address);
                    if (column < 0 || column >= MAX_COLUMNS) throw new IllegalArgumentException("column " + address);
                    blanks += Math.max(0, column - before - 1);
                    if (blanks > MAX_BLANKS) throw new IllegalArgumentException(Texts.get("xlsx.large"));
                    type = xml.getAttributeValue(null, "t");
                }
                case "v" -> put(rows, row, column, value(xml.getElementText(), type, shared));
                case "is" -> put(rows, row, column, text(xml, "is"));
                default -> {
                }
            }
        }
        while (!rows.isEmpty() && rows.getLast().stream().allMatch(String::isBlank)) rows.removeLast();
        return rows;
    }

    private static int column(String address) {
        int column = 0;
        for (int i = 0; i < address.length() && Character.isLetter(address.charAt(i)); i++) {
            column = column * 26 + Character.toUpperCase(address.charAt(i)) - 'A' + 1;
            if (column < 1 || column > MAX_COLUMNS) throw new IllegalArgumentException("column " + address);
        }
        return column - 1;
    }

    private static void put(List<List<String>> rows, int line, int column, String value) {
        while (rows.size() <= line) rows.add(new ArrayList<>());
        List<String> row = rows.get(line);
        while (row.size() <= column) row.add("");
        row.set(column, value);
    }

    private static String value(String value, String type, List<String> shared) {
        if ("s".equals(type)) return shared.get(Integer.parseInt(value.strip()));
        if ("b".equals(type)) return value.equals("1") ? "TRUE" : "FALSE";
        if ("e".equals(type)) return "";
        if (type == null || type.equals("n")) {
            BigDecimal number = new BigDecimal(value.strip()).stripTrailingZeros();
            // Writing out all zeros of a value such as 1E999999999 would fill the memory. Exponents in Excel go up to
            // 308
            return Math.abs((long) number.scale()) > 400 ? value.strip() : number.toPlainString();
        }
        return value;
    }

    static byte[] write(Sheet sheet) throws IOException {
        int columns = sheet.rows().stream().mapToInt(List::size).max().orElse(1);
        StringBuilder xml = new StringBuilder("<worksheet xmlns=\"" + MAIN + "\"><sheetViews><sheetView workbookViewId=\"0\">"
                + "<pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/></sheetView></sheetViews>"
                + "<cols><col min=\"1\" max=\"" + Math.max(1, columns) + "\" width=\"24\" customWidth=\"1\"/></cols><sheetData>");
        for (int i = 0; i < sheet.rows().size(); i++) {
            xml.append("<row r=\"").append(i + 1).append("\">");
            List<String> row = sheet.rows().get(i);
            for (int j = 0; j < row.size(); j++) {
                if (row.get(j).isEmpty()) continue;
                xml.append("<c r=\"").append(address(j)).append(i + 1).append("\" t=\"inlineStr\" s=\"").append(i == 0 ? 1 : 0)
                        .append("\"><is><t xml:space=\"preserve\">").append(escape(row.get(j))).append("</t></is></c>");
            }
            xml.append("</row>");
        }
        xml.append("</sheetData></worksheet>");

        String types = "application/vnd.openxmlformats-officedocument.spreadsheetml.";
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            entry(zip, "[Content_Types].xml", "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                    + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                    + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                    + "<Override PartName=\"/xl/workbook.xml\" ContentType=\"" + types + "sheet.main+xml\"/>"
                    + "<Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"" + types + "worksheet+xml\"/>"
                    + "<Override PartName=\"/xl/styles.xml\" ContentType=\"" + types + "styles+xml\"/></Types>");
            entry(zip, "_rels/.rels", relations(Map.of("rId1", "officeDocument xl/workbook.xml")));
            entry(zip, "xl/workbook.xml", "<workbook xmlns=\"" + MAIN + "\" xmlns:r=\"" + RELATIONS + "\"><sheets><sheet name=\""
                    + escape(sheet.name()) + "\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>");
            entry(zip, "xl/_rels/workbook.xml.rels", relations(Map.of("rId1", "worksheet worksheets/sheet1.xml", "rId2",
                    "styles styles.xml")));
            entry(zip, "xl/styles.xml", "<styleSheet xmlns=\"" + MAIN + "\"><fonts count=\"2\"><font><sz val=\"11\"/></font>"
                    + "<font><b/><sz val=\"11\"/></font></fonts><fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill>"
                    + "<fill><patternFill patternType=\"gray125\"/></fill></fills><borders count=\"1\"><border/></borders>"
                    + "<cellStyleXfs count=\"1\"><xf/></cellStyleXfs><cellXfs count=\"2\"><xf numFmtId=\"49\" applyNumberFormat=\"1\"/>"
                    + "<xf numFmtId=\"49\" fontId=\"1\" applyNumberFormat=\"1\" applyFont=\"1\"/></cellXfs></styleSheet>");
            entry(zip, "xl/worksheets/sheet1.xml", xml.toString());
        }
        return bytes.toByteArray();
    }

    private static String relations(Map<String, String> targets) {
        StringBuilder xml = new StringBuilder("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">");
        targets.forEach((id, target) -> xml.append("<Relationship Id=\"").append(id).append("\" Type=\"").append(RELATIONS).append('/')
                .append(target.replace(" ", "\" Target=\"")).append("\"/>"));
        return xml.append("</Relationships>").toString();
    }

    private static void entry(ZipOutputStream zip, String name, String xml) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n" + xml).getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static String address(int column) {
        String address = "";
        for (int i = column + 1; i > 0; i = (i - 1) / 26) address = (char) ('A' + (i - 1) % 26) + address;
        return address;
    }

    /**
     * Removes control characters that XML does not allow, and keeps a literal _x0041_ from being read as another
     * character.
     */
    private static String escape(String text) {
        String plain = text.replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\uFFFE\\uFFFF]", "");
        return StringUtil.escapeXmlEntities(ESCAPED.matcher(plain).replaceAll("_x005F_x$1_"));
    }
}
