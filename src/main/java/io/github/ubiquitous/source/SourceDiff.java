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
 * 연결하면 용어 사전 파일에서 없어질 내용. added는 파일에만 있는 용어이고, changed는 원본에도 있지만 값이 다른 용어다.
 * newColumns는 added를 올리려면 원본에 더해야 하는 열이며, unread는 용어로 읽지 못한 행의 수다.
 */
record SourceDiff(List<ImportPlan.Row> added, List<ImportPlan.Row> changed, List<String> newColumns, int unread) {

    /** rows는 원본의 표이며 첫 행은 머리글이다. */
    static SourceDiff between(GlossaryService glossary, List<List<String>> rows) throws IOException {
        String source = GlossaryMarkdown.replaceTables("", "", rows);
        if (!GlossaryMarkdown.hasTable(source)) throw new IOException(Texts.get("source.no.header"));
        List<String> columns = glossary.columns();
        List<List<String>> file = new ArrayList<>(List.of(columns.stream().map(glossary::title).toList()));
        for (Term term : glossary.terms()) file.add(columns.stream().map(term::get).toList());
        ImportPlan plan = ImportPlan.of(GlossaryMarkdown.parse(source), new Sheet("", file), columns, true);
        List<ImportPlan.Row> added = plan.rows().stream().filter(row -> row.status() == Status.ADD).toList();
        List<ImportPlan.Row> changed = plan.rows().stream().filter(row -> row.status() == Status.CHANGE || row.status() == Status.SKIP).toList();
        String uploaded = GlossaryMarkdown.merge(source, List.of(), added.stream().map(ImportPlan.Row::term).toList());
        return new SourceDiff(added, changed, TableChange.between(GlossaryMarkdown.rows(source), GlossaryMarkdown.rows(uploaded)).newColumns(), glossary.unread());
    }

    List<Term> newTerms() {
        return added.stream().map(ImportPlan.Row::term).toList();
    }

    boolean isEmpty() {
        return added.isEmpty() && changed.isEmpty() && unread == 0;
    }

    /** 사용자가 확인한 것과 같은 용어가 바뀐다. 원본에서 행이 밀린 것은 상관없다. */
    boolean sameAs(@Nullable SourceDiff other) {
        return other != null && newTerms().equals(other.newTerms()) && newColumns.equals(other.newColumns) && unread == other.unread
                && changed.stream().map(ImportPlan.Row::term).toList().equals(other.changed.stream().map(ImportPlan.Row::term).toList());
    }
}
