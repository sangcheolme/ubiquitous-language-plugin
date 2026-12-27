package io.github.ubiquitous.source;

import io.github.ubiquitous.Texts;
import io.github.ubiquitous.exchange.Sheet;

import java.io.IOException;
import java.util.List;
import java.util.stream.IntStream;

/**
 * 원본의 표에서 용어가 있는 부분. lines와 columns는 rows의 행과 열이 원본 표의 몇 번째인지 적은 0부터의 번호다.
 * 빈 행과 제목이 없는 열을 빼므로 번호가 이어지지 않을 수 있다. width는 원본 표의 열 수다.
 */
public record SourceTable(List<List<String>> rows, List<Integer> lines, List<Integer> columns, int width) {

    public static SourceTable of(List<List<String>> all) throws IOException {
        Sheet sheet = new Sheet("", all);
        if (!sheet.hasGlossary()) throw new IOException(Texts.get("source.no.header"));
        List<String> header = all.get(sheet.header());
        List<Integer> columns = IntStream.range(0, header.size()).filter(i -> !header.get(i).isBlank()).boxed().toList();
        List<Integer> lines = IntStream.range(sheet.header(), all.size())
                .filter(i -> columns.stream().anyMatch(column -> column < all.get(i).size() && !all.get(i).get(column).isBlank())).boxed().toList();
        List<List<String>> rows = lines.stream().map(all::get).map(row -> columns.stream()
                .map(column -> column < row.size() ? row.get(column) : "").toList()).toList();
        return new SourceTable(rows, lines, columns, all.stream().mapToInt(List::size).max().orElse(0));
    }
}
