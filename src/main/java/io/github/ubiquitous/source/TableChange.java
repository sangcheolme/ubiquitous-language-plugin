package io.github.ubiquitous.source;

import java.util.ArrayList;
import java.util.List;

/**
 * 표에서 바뀐 곳. 행과 열의 번호는 바꾸기 전의 표를 기준으로 하며 머리글이 0행이다.
 * 새 열은 표의 오른쪽 끝에, 새 행은 맨 아래에 더한다. 셀의 열 번호는 새 열을 더한 뒤의 번호다.
 */
public record TableChange(List<String> newColumns, List<Cell> cells, List<List<String>> newRows, List<Integer> deletedRows) {

    public record Cell(int row, int column, String value) {
    }

    /** 사전의 수정은 행을 지우거나, 칸을 고치며 끝에 더하는 두 가지뿐이라 순서대로 비교하면 된다. */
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
