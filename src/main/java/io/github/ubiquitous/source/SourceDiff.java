package io.github.ubiquitous.source;

import io.github.ubiquitous.Texts;
import io.github.ubiquitous.exchange.ImportPlan;
import io.github.ubiquitous.exchange.ImportPlan.Status;
import io.github.ubiquitous.exchange.Sheet;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * What disappears from the glossary file when a source is linked. {@code added} are terms only in the file, and {@code
 * changed} are terms with different values in the source. {@code newColumns} must be added to the source to upload
 * {@code added}, and {@code unread} is the number of rows that could not be read as terms.
 */
record SourceDiff(List<ImportPlan.Row> added, List<ImportPlan.Row> changed, List<String> newColumns, int unread) {

    /** {@code rows} is the table of the source, starting with the header. */
    static SourceDiff between(GlossaryService glossary, List<List<String>> rows) throws IOException {
        String source = GlossaryMarkdown.replaceTables("", "", rows);
        if (!GlossaryMarkdown.hasTable(source)) throw new IOException(Texts.get("source.no.header"));
        List<String> columns = glossary.columns();
        List<List<String>> file = new ArrayList<>(List.of(columns.stream().map(glossary::title).toList()));
        for (Term term : glossary.terms()) file.add(columns.stream().map(term::get).toList());
        ImportPlan plan = ImportPlan.of(GlossaryMarkdown.parse(source), new Sheet("", file), columns, true);
        List<ImportPlan.Row> added = plan.rows().stream().filter(row -> row.status() == Status.ADD).toList();
        List<ImportPlan.Row> changed = plan.rows().stream().filter(row -> row.status() == Status.CHANGE || row.status() == Status.SKIP)
                .toList();
        String uploaded = GlossaryMarkdown.merge(source, List.of(), added.stream().map(ImportPlan.Row::term).toList());
        return new SourceDiff(added, changed, TableChange.between(GlossaryMarkdown.rows(source), GlossaryMarkdown.rows(uploaded))
                .newColumns(), glossary.unread());
    }

    List<Term> newTerms() {
        return added.stream().map(ImportPlan.Row::term).toList();
    }

    boolean isEmpty() {
        return added.isEmpty() && changed.isEmpty() && unread == 0;
    }

    /** Whether the same terms change as the user confirmed. Rows that only moved in the source do not matter. */
    boolean sameAs(@Nullable SourceDiff other) {
        return other != null && newTerms().equals(other.newTerms()) && newColumns.equals(other.newColumns) && unread == other.unread
                && changed.stream().map(ImportPlan.Row::term).toList().equals(other.changed.stream().map(ImportPlan.Row::term).toList());
    }
}
