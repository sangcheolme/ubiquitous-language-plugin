package io.github.ubiquitous.exchange;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class TermFilesTest {

    private static final List<List<String>> ROWS = List.of(List.of("한국어", "영어", "메모"),
            List.of("협력사", "Party", "쉼표, \"따옴표\"\n둘째 줄 <&> _x0041_ 🙂"), List.of("회원", "Member", "=1+1"), List.of("강의", "", "끝 "));

    @Test
    public void readsBackWhatWasWritten() throws Exception {
        for (String extension : List.of("xlsx", "csv")) {
            Path file = Files.createTempFile("terms", "." + extension);
            TermFiles.write(file, new Sheet("용어 & 사전", ROWS));
            assertEquals(ROWS, TermFiles.read(file).getFirst().rows());
        }
    }

    @Test
    public void csvValuesDoNotBecomeExcelFormulas() throws Exception {
        List<List<String>> rows = List.of(List.of("용어", "설명"), List.of("=HYPERLINK(\"x\")", "- 목록"), List.of("'=이미 붙음", "'그냥 따옴표"),
                List.of("@a", "+1"));
        Path file = Files.createTempFile("terms", ".csv");
        TermFiles.write(file, new Sheet("용어", rows));
        String text = Files.readString(file);
        assertTrue(text, text.contains("\"'=HYPERLINK") && text.contains(",'- 목록") && text.contains("''=이미 붙음,'그냥 따옴표")
                && text.contains("'@a,'+1"));
        assertEquals(rows, TermFiles.read(file).getFirst().rows());
    }

    @Test
    public void forgedColumnNumbersCannotFillTheMemory() throws Exception {
        StringBuilder wide = new StringBuilder();
        for (int i = 1; i <= 400; i++) wide.append("<row r=\"").append(i).append("\"><c r=\"XFD").append(i).append("\"><v>1</v></c></row>");
        for (String rows : List.of("<row r=\"1\"><c r=\"ZZZZZZ1\"><v>1</v></c></row>", "<row r=\"1\"><c r=\"XFE1\"><v>1</v></c></row>",
                wide.toString())) {
            byte[] file = zip(Map.of("xl/workbook.xml", "<workbook><sheets><sheet name=\"용어\" id=\"r\"/></sheets></workbook>",
                    "xl/_rels/workbook.xml.rels", "<Relationships><Relationship Id=\"r\" Target=\"s.xml\"/></Relationships>",
                    "xl/s.xml", "<worksheet>" + rows + "</worksheet>"));
            assertThrows(IOException.class, () -> Xlsx.read(file));
        }
    }

    @Test
    public void readsCsvSavedByExcel() {
        String csv = "용어;코드\r\n\"a;b\";\"큰 \"\"따옴표\"\"\"\r\n";
        List<List<String>> rows = List.of(List.of("용어", "코드"), List.of("a;b", "큰 \"따옴표\""));
        for (Charset charset : List.of(StandardCharsets.UTF_8, Charset.forName("MS949"), StandardCharsets.UTF_16)) {
            assertEquals(rows, TermFiles.parseCsv(TermFiles.decode(csv.getBytes(charset))));
        }
        assertEquals(rows, TermFiles.parseCsv(TermFiles.decode(("\uFEFF" + csv).getBytes(StandardCharsets.UTF_8))));
        assertEquals(List.of(List.of("a", "b"), List.of("c", "")), TermFiles.parseCsv("a\tb\nc\t\n\n"));
    }

    @Test
    public void readsTheStructureExcelSaves() throws Exception {
        String main = " xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"";
        List<Sheet> sheets = Xlsx.read(zip(Map.of(
                "xl/workbook.xml", "<workbook" + main + " xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">"
                        + "<sheets><sheet name=\"표지\" sheetId=\"7\" r:id=\"rId2\"/><sheet name=\"용어\" sheetId=\"3\" "
                        + "r:id=\"rId1\"/></sheets></workbook>",
                "xl/_rels/workbook.xml.rels", "<Relationships><Relationship Id=\"rId1\" Target=\"worksheets/sheet1.xml\"/>"
                        + "<Relationship Id=\"rId2\" Target=\"/xl/worksheets/sheet2.xml\"/></Relationships>",
                "xl/sharedStrings.xml", "<sst" + main + "><si><t>한국어</t></si><si><r><t>영</t></r><r><rPr><b/></rPr><t>어</t></r></si>"
                        + "<si><t>会員</t><rPh sb=\"0\" eb=\"2\"><t>カイイン</t></rPh></si></sst>",
                "xl/worksheets/sheet1.xml", "<worksheet" + main
                + "><sheetData><row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"C1\" t=\"s\"><v>1</v></c></row>"
                        + "<row r=\"2\"><c r=\"A2\" t=\"s\"><v>2</v></c><c r=\"B2\"><v>12.50</v></c><c r=\"C2\" "
                        + "t=\"str\"><f>A1&amp;\"x\"</f><v>Member</v></c><c r=\"D2\" s=\"4\"/></row></sheetData></worksheet>",
                "xl/worksheets/sheet2.xml", "<worksheet" + main
                + "><sheetData><row r=\"1\"><c r=\"A1\" t=\"inlineStr\"><is><t>안내</t></is></c></row></sheetData></worksheet>")));
        assertEquals(List.of("표지", "용어"), sheets.stream().map(Sheet::name).toList());
        assertEquals(List.of(List.of("한국어", "", "영어"), List.of("会員", "12.5", "Member")), sheets.get(1).rows());
        assertTrue(sheets.get(1).hasGlossary());
        assertEquals(false, sheets.get(0).hasGlossary());
    }

    @Test
    public void countsRowsMissingFromTheFile() throws Exception {
        List<Sheet> sheets = Xlsx.read(zip(Map.of("xl/workbook.xml", "<workbook><sheets><sheet name=\"용어\" id=\"r\"/></sheets></workbook>",
                "xl/_rels/workbook.xml.rels", "<Relationships><Relationship Id=\"r\" Target=\"s.xml\"/></Relationships>",
                "xl/s.xml", "<worksheet><row r=\"1\"><c t=\"inlineStr\"><is><t>용어</t></is></c></row>"
                        + "<row r=\"4\"><c t=\"inlineStr\"><is><t>회원</t></is></c></row></worksheet>")));
        assertEquals(List.of(List.of("용어"), List.of(), List.of(), List.of("회원")), sheets.getFirst().rows());
    }

    @Test
    public void doesNotWriteOutNumbersWithLargeExponents() throws Exception {
        List<Sheet> sheets = Xlsx.read(zip(Map.of("xl/workbook.xml", "<workbook><sheets><sheet name=\"용어\" id=\"r\"/></sheets></workbook>",
                "xl/_rels/workbook.xml.rels", "<Relationships><Relationship Id=\"r\" Target=\"s.xml\"/></Relationships>",
                "xl/s.xml", "<worksheet><row r=\"1\"><c><v>1E9999999</v></c><c><v>1E-9999999</v></c><c><v>1.5E3</v></c></row></worksheet>")));
        assertEquals(List.of(List.of("1E9999999", "1E-9999999", "1500")), sheets.getFirst().rows());
    }

    @Test
    public void explainsWhyAFileIsUnreadable() throws Exception {
        assertThrows(IOException.class, () -> Xlsx.read("엑셀 아님".getBytes(StandardCharsets.UTF_8)));
        Path secret = Files.writeString(Files.createTempFile("secret", ".txt"), "SECRET");
        // XML that pulls in an external file must not reveal its content
        byte[] attack = zip(Map.of("xl/workbook.xml", "<!DOCTYPE a [<!ENTITY x SYSTEM \"" + secret.toUri()
                + "\">]><workbook><sheets><sheet name=\"&x;\" id=\"r\"/></sheets></workbook>",
                "xl/_rels/workbook.xml.rels", "<Relationships><Relationship Id=\"r\" Target=\"s.xml\"/></Relationships>",
                "xl/s.xml", "<worksheet><row><c t=\"inlineStr\"><is><t>a</t></is></c></row></worksheet>"));
        try {
            assertTrue(Xlsx.read(attack).stream().noneMatch(sheet -> String.valueOf(sheet.name()).contains("SECRET")));
        } catch (IOException expected) {
            assertTrue(!expected.getMessage().contains("SECRET"));
        }
        Path old = Files.createTempFile("terms", ".xls");
        assertThrows(IOException.class, () -> TermFiles.read(old));
    }

    private static byte[] zip(Map<String, String> files) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (var file : new TreeMap<>(files).entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue().getBytes(StandardCharsets.UTF_8));
            }
        }
        return bytes.toByteArray();
    }
}
