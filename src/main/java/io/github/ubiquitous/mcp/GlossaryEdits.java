package io.github.ubiquitous.mcp;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.ThrowableComputable;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.exchange.ImportPlan;
import io.github.ubiquitous.exchange.ImportPlan.Row;
import io.github.ubiquitous.exchange.ImportPlan.Status;
import io.github.ubiquitous.exchange.Sheet;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.source.GlossarySource;
import io.github.ubiquitous.source.SourceLink;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Has the user approve additions and edits requested by a coding agent, and saves them to the glossary's source. It
 * reads the source and waits for the user, so call it in the background. Errors for the agent are thrown as
 * IOException.
 */
final class GlossaryEdits {

    record NewTerm(String word, String code, String description, String type, String abbreviation) {
    }

    record Addition(List<NewTerm> terms) {
    }

    /** {@code term} is the term to edit and the rest are new values. Null leaves a value as it is. */
    record Update(String term, String word, String code, String description, String type, String abbreviation) {
    }

    /** Shows the changes and returns only the rows the user approved. Called on the EDT. */
    interface Approval {
        List<Row> ask(Project project, List<Row> rows);
    }

    private static final List<String> COLUMNS = List.of(GlossaryMarkdown.TERM, GlossaryMarkdown.CODE,
            GlossaryMarkdown.DESCRIPTION, GlossaryMarkdown.TYPE, GlossaryMarkdown.ABBREVIATION);
    private static final String DECLINED =
            "The user declined in the IDE, so nothing was saved. Do not try again or edit the glossary file unless the user asks.";

    private GlossaryEdits() {
    }

    static String add(Project project, Addition request, Approval approval) throws IOException {
        List<NewTerm> wanted = request == null || request.terms == null
                ? List.of() : request.terms.stream().filter(Objects::nonNull).toList();
        if (wanted.isEmpty()) throw new IOException("Give at least one term.");
        readLatest(project);
        return onEdt(() -> {
            GlossaryService glossary = GlossaryService.getInstance(project);
            List<Term> terms = glossary.terms();
            // Adding a term should not create a type column in a glossary that has none
            boolean typed = glossary.newTermColumns().contains(GlossaryMarkdown.TYPE);
            List<List<String>> rows = new ArrayList<>(List.of(COLUMNS));
            for (NewTerm term : wanted) {
                rows.add(List.of(text(term.word), text(term.code), text(GlossaryMarkdown.DESCRIPTION, term.description),
                        typed ? Term.typeFor(text(term.type), text(term.word), terms) : "", text(term.abbreviation)));
            }
            List<String> answer = new ArrayList<>();
            List<Row> additions = new ArrayList<>();
            for (Row row : ImportPlan.of(terms, new Sheet("", rows), COLUMNS, false).rows()) {
                switch (row.status()) {
                    case ADD -> additions.add(row);
                    case SKIP -> answer.add("Skipped " + label(row.term()) + ": " + row.reason());
                    default -> answer.add("Already in the glossary, unchanged: " + row.existing().toLine().substring(2)
                            + ". Use update_glossary_term if the user wants to change it.");
                }
            }
            if (!additions.isEmpty()) {
                List<Row> approved = approval.ask(project, additions);
                if (approved.isEmpty()) {
                    answer.addFirst(DECLINED);
                } else {
                    glossary.merge(Map.of(), approved.stream().map(Row::term).toList());
                    additions.stream().filter(row -> !approved.contains(row))
                            .forEach(row -> answer.addFirst("The user declined " + label(row.term()) + "."));
                    answer.addFirst("Saved: " + String.join(", ", approved.stream().map(row -> label(row.term())).toList()));
                }
            }
            return String.join("\n", answer);
        });
    }

    static String update(Project project, Update request, Approval approval) throws IOException {
        if (request == null || text(request.term).isEmpty()) throw new IOException("Give the term to change.");
        readLatest(project);
        return onEdt(() -> {
            GlossaryService glossary = GlossaryService.getInstance(project);
            List<Term> terms = glossary.terms();
            Term term = find(terms, request.term);
            Map<String, String> changes = new LinkedHashMap<>();
            change(changes, term, GlossaryMarkdown.TERM, request.word);
            change(changes, term, GlossaryMarkdown.CODE, request.code);
            change(changes, term, GlossaryMarkdown.DESCRIPTION, request.description);
            change(changes, term, GlossaryMarkdown.TYPE, request.type == null ? null : Term.typeFor(request.type, term.word(), terms));
            change(changes, term, GlossaryMarkdown.ABBREVIATION, request.abbreviation);
            if (changes.isEmpty()) return "Nothing to change. The glossary already says: " + term.toLine().substring(2);
            for (String name : List.of(GlossaryMarkdown.TERM, GlossaryMarkdown.CODE)) {
                if ("".equals(changes.get(name))) throw new IOException("The word and the code name cannot be empty.");
            }
            String word = changes.get(GlossaryMarkdown.TERM);
            if (word != null && terms.stream().anyMatch(other -> other != term && other.word().equalsIgnoreCase(word))) {
                throw new IOException("Another term is already called " + word + ".");
            }
            Row row = new Row(0, Status.CHANGE, term, term, changes, "");
            if (approval.ask(project, List.of(row)).isEmpty()) return DECLINED;
            glossary.merge(Map.of(term, changes), List.of());
            boolean renamed = !term.isVerb() && (word != null || changes.containsKey(GlossaryMarkdown.CODE));
            return "Saved. " + label(term) + " is now " + changes.getOrDefault(GlossaryMarkdown.TERM, term.word()) + " = "
                    + changes.getOrDefault(GlossaryMarkdown.CODE, term.code()) + "." + (renamed
                    ? " Only the glossary changed. Names and comments in the code may still use the old term, so ask the user whether to "
                    + "update them." : "");
        });
    }

    private static void change(Map<String, String> changes, Term term, String column, String value) {
        if (value != null && !text(column, value).equals(ImportPlan.clean(column, term.get(column))))
            changes.put(column, text(column, value));
    }

    /** Looks up by term first, then by code name. */
    private static Term find(List<Term> terms, String wanted) throws IOException {
        String name = text(wanted);
        List<Term> found = terms.stream().filter(term -> ImportPlan.clean(term.word()).equalsIgnoreCase(name)).toList();
        if (found.isEmpty()) found = terms.stream().filter(term -> ImportPlan.clean(term.code()).equalsIgnoreCase(name)).toList();
        if (found.isEmpty()) throw new IOException("No term is called " + name + ". Look it up with find_glossary_terms first.");
        if (found.size() > 1) {
            throw new IOException(found.size() + " terms match " + name + ": "
                    + String.join(", ", found.stream().map(GlossaryEdits::label).toList())
                    + ". Ask the user to edit it in the glossary tool window.");
        }
        return found.getFirst();
    }

    /**
     * If the source is elsewhere, fetches it first so that duplicates are checked against the current content. Never
     * opens a sign-in window.
     */
    private static void readLatest(Project project) throws IOException {
        GlossaryService glossary = GlossaryService.getInstance(project);
        SourceLink link = onEdt(() -> {
            glossary.refresh(false);
            return glossary.link();
        });
        if (link == null) return;
        GlossarySource source = link.source();
        if (!source.ready(link.location())) {
            throw new IOException("The glossary is kept in " + source.name() + " and the IDE is not signed in to it. "
                    + "Ask the user to press Refresh in the glossary tool window of the IDE and sign in.");
        }
        List<List<String>> rows = source.read(link.location()).rows();
        onEdt(() -> {
            glossary.refresh(false);
            if (!link.sameAs(glossary.link())) throw new IOException(Texts.get("error.changed"));
            glossary.checkConflicts();
            if (glossary.copyEdited()) throw new IOException(Texts.get("source.edited", source.name()));
            glossary.pull(source, link.location(), rows, true);
            return null;
        });
    }

    /** Waits until any other dialog is closed. */
    private static <T> T onEdt(ThrowableComputable<T, IOException> work) throws IOException {
        Ref<T> result = new Ref<>();
        Ref<IOException> error = new Ref<>();
        ApplicationManager.getApplication().invokeAndWait(() -> {
            try {
                result.set(work.compute());
            } catch (IOException e) {
                error.set(e);
            } catch (ProcessCanceledException e) {
                error.set(new IOException("The user canceled it in the IDE. Nothing was saved."));
            }
        }, ModalityState.nonModal());
        if (!error.isNull()) throw error.get();
        return result.get();
    }

    private static String label(Term term) {
        return term.word() + " = " + term.code();
    }

    private static String text(String column, String value) {
        return value == null ? "" : ImportPlan.clean(column, value);
    }

    private static String text(String value) {
        return value == null ? "" : ImportPlan.clean(value);
    }
}
