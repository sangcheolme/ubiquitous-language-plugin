package io.github.ubiquitous.exchange;

import io.github.ubiquitous.glossary.GlossaryMarkdown;

import java.util.List;

/** 파일에서 읽은 표 하나. 행마다 칸 수가 다를 수 있다. */
public record Sheet(String name, List<List<String>> rows) {

    /** 머리글 행의 번호. 제목이나 빈 줄이 위에 있어도 용어 표의 머리글로 보이는 행을 찾고, 없으면 첫 행으로 본다. */
    public int header() {
        for (int i = 0; i < Math.min(rows.size(), 30); i++) if (isGlossary(rows.get(i))) return i;
        for (int i = 0; i < rows.size(); i++) if (rows.get(i).stream().anyMatch(cell -> !cell.isBlank())) return i;
        return 0;
    }

    public boolean hasGlossary() {
        return !rows.isEmpty() && isGlossary(rows.get(header()));
    }

    private static boolean isGlossary(List<String> row) {
        List<String> names = GlossaryMarkdown.columnNames(row);
        return names.contains(GlossaryMarkdown.TERM)
                && (names.contains(GlossaryMarkdown.CODE) || names.contains(GlossaryMarkdown.DESCRIPTION));
    }
}
