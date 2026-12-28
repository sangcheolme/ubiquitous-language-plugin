package io.github.ubiquitous.source;

import io.github.ubiquitous.Texts;
import io.github.ubiquitous.exchange.Sheet;

import java.io.IOException;
import java.util.List;
import java.util.stream.IntStream;

/**
 * The part of a source table that holds terms. {@code lines} and {@code columns} give the zero-based position in the
 * source table for each row and column of {@code rows}. Empty rows and untitled columns are left out, so the numbers
 * can have gaps. {@code width} is the number of columns in the source table.
 */
public record SourceTable(List<List<String>> rows, List<Integer> lines, List<Integer> columns, int width) {

    public static SourceTable of(List<List<String>> all) throws IOException {
        Sheet sheet = new Sheet("", all);
        if (!sheet.hasGlossary()) throw new IOException(Texts.get("source.no.header"));
        List<String> header = all.get(sheet.header());
        List<Integer> columns = IntStream.range(0, header.size()).filter(i -> !header.get(i).isBlank()).boxed().toList();
        List<Integer> lines = IntStream.range(sheet.header(), all.size())
                .filter(i -> columns.stream().anyMatch(column -> column < all.get(i).size() && !all.get(i).get(column).isBlank())).boxed()
                .toList();
        List<List<String>> rows = lines.stream().map(all::get).map(row -> columns.stream()
                .map(column -> column < row.size() ? row.get(column) : "").toList()).toList();
        return new SourceTable(rows, lines, columns, all.stream().mapToInt(List::size).max().orElse(0));
    }
}
