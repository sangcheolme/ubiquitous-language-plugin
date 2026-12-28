package io.github.ubiquitous.source;

import java.util.ArrayList;
import java.util.List;

/**
 * What changed in a table. Row and column numbers refer to the table before the change, with the header as row 0. New
 * columns go to the right end and new rows to the bottom. Column numbers of cells count the new columns.
 */
public record TableChange(List<String> newColumns, List<Cell> cells, List<List<String>> newRows, List<Integer> deletedRows) {

    public record Cell(int row, int column, String value) {
    }

    /** The glossary either deletes rows, or edits cells and appends, so comparing in order is enough. */
    public static TableChange between(List<List<String>> before, List<List<String>> after) {
        List<Integer> deleted = new ArrayList<>();
        if (after.size() < before.size()) {
            for (int i = 0, next = 0; i < before.size(); i++) {
                if (next < after.size() && before.get(i).equals(after.get(next))) next++;
                else deleted.add(i);
            }
            if (before.size() - deleted.size() != after.size()) throw new IllegalStateException("rows were deleted and edited at once");
            return new TableChange(List.of(), List.of(), List.of(), deleted);
        }
        int width = before.getFirst().size();
        List<String> header = after.getFirst();
        List<Cell> cells = new ArrayList<>();
        for (int row = 1; row < before.size(); row++) {
            for (int column = 0; column < header.size(); column++) {
                String value = after.get(row).get(column);
                if (!value.equals(column < width ? before.get(row).get(column) : "")) cells.add(new Cell(row, column, value));
            }
        }
        return new TableChange(List.copyOf(header.subList(width, header.size())), cells,
                List.copyOf(after.subList(before.size(), after.size())), deleted);
    }

    public boolean isEmpty() {
        return newColumns.isEmpty() && cells.isEmpty() && newRows.isEmpty() && deletedRows.isEmpty();
    }
}
