package io.github.ubiquitous.exchange;

import io.github.ubiquitous.glossary.GlossaryMarkdown;

import java.util.List;

/** One table read from a file. Rows can have different numbers of cells. */
public record Sheet(String name, List<List<String>> rows) {

    /**
     * The index of the header row. Skips titles and blank rows to find one that looks like a glossary header, or falls
     * back to the first row.
     */
    public int header() {
        int top = Math.min(rows.size(), 30);
        for (int i = 0; i < top; i++) {
            // Prefers a clear title such as Term over one such as Name, which other tables have too
            int term = GlossaryMarkdown.columnNames(rows.get(i)).indexOf(GlossaryMarkdown.TERM);
            if (isGlossary(rows.get(i)) && !GlossaryMarkdown.isPlainTerm(rows.get(i).get(term))) return i;
        }
        for (int i = 0; i < top; i++) if (isGlossary(rows.get(i))) return i;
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
