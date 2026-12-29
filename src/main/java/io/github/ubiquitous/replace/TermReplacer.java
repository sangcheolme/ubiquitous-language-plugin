package io.github.ubiquitous.replace;

import io.github.ubiquitous.Notices;
import io.github.ubiquitous.ProjectFiles;
import io.github.ubiquitous.Texts;
import com.intellij.execution.ExecutionException;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import io.github.ubiquitous.ai.AiClient;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * When a term is edited in the glossary, asks whether to apply it to the project. If the user agrees, shows what the AI
 * edited and applies it.
 */
public final class TermReplacer {

    /** With more files than this, the AI is likely to miss places in one run. */
    private static final int MAX_FILES = 100;
    /** How often the AI is asked to fix places it missed. */
    private static final int RETRIES = 2;

    private TermReplacer() {
    }

    /**
     * If the term and the code name were both edited, asks about the second after the first is done, so that the same
     * file is not edited by both at once.
     */
    public static void offer(Project project, List<TermChange> changes) {
        if (changes.isEmpty()) return;
        offer(project, changes.getFirst(), () -> offer(project, changes.subList(1, changes.size())));
    }

    private static void offer(Project project, TermChange change, Runnable next) {
        new Task.Backgroundable(project, Texts.get("replace.searching", change.from())) {
            private Map<String, ProjectCopy.Source> sources = Map.of();
            private final List<String> secret = new ArrayList<>();
            private final Set<String> sensitive = new HashSet<>();

            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                sources = ProjectCopy.find(project, change, secret);
                if (sources.size() > MAX_FILES) return;
                sources.forEach((path, source) -> {
                    indicator.checkCanceled();
                    if (ProjectFiles.mayHoldSecret(source.file().getName(), source.text())) sensitive.add(path);
                });
            }

            @Override
            public void onSuccess() {
                if (sources.isEmpty()) {
                    if (!secret.isEmpty()) TermReplacer.notify(project, unsent(change, secret), NotificationType.WARNING);
                    next.run();
                    return;
                }
                if (sources.size() > MAX_FILES) {
                    TermReplacer.notify(project, Texts.get("replace.too.many", change.from(), sources.size(), MAX_FILES),
                            NotificationType.WARNING);
                    next.run();
                    return;
                }
                SendDialog dialog = new SendDialog(project, change, sources, sensitive, secret);
                if (dialog.showAndGet()) edit(project, change, dialog.selected(), dialog.unsent(), next);
                else next.run();
            }
        }.queue();
    }

    private static String unsent(TermChange change, List<String> files) {
        int more = files.size() - 5;
        return Texts.get("replace.unsent", change.from(), String.join(", ", files.subList(0, Math.min(5, files.size())))
                + (more > 0 ? " " + Texts.get("replace.unsent.more", more) : ""));
    }

    private static void edit(Project project, TermChange change, Map<String, ProjectCopy.Source> sources, List<String> unsent,
            Runnable next) {
        new Task.Backgroundable(project, Texts.get("replace.running", change.from(), change.to()), true) {
            private ProjectCopy.Result result;

            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                indicator.setIndeterminate(true);
                try {
                    result = TermReplacer.run(change, sources, GlossaryService.getInstance(project).terms(), indicator)
                            .withUnsent(unsent);
                } catch (ExecutionException | IOException e) {
                    TermReplacer.notify(project, e.getMessage(), NotificationType.ERROR);
                }
            }

            @Override
            public void onSuccess() {
                if (result != null) review(project, change, result);
                next.run();
            }
        }.queue();
    }

    /** Runs the AI on a copy and returns the differences. The project is not changed. */
    static ProjectCopy.Result run(TermChange change, Map<String, ProjectCopy.Source> sources, List<Term> terms,
                                  ProgressIndicator indicator) throws ExecutionException, IOException {
        try (ProjectCopy copy = ProjectCopy.create(sources)) {
            String prompt = prompt(change, List.copyOf(sources.keySet()), terms);
            copy.answer(AiClient.edit(copy.dir(), prompt, indicator));
            for (int i = 0; i < RETRIES; i++) {
                List<String> left = copy.leftovers(change.pattern());
                if (left.isEmpty()) break;
                copy.answer(AiClient.edit(copy.dir(), prompt
                        + "\nThe old term is still in the places below after the previous pass. Check them against the declarations "
                        + "you already changed, fix what was missed now, and list what you left on purpose in skipped.\n"
                        + String.join("\n", left) + "\n", indicator));
            }
            return copy.result(change.pattern());
        }
    }

    private static String prompt(TermChange change, List<String> paths, List<Term> terms) {
        Pattern pattern = change.pattern();
        // When changing 'order', keeps 'order item', a separate term in the glossary, from being changed too
        String separate = String.join("\n", terms.stream()
                .filter(term -> pattern.matcher(term.word()).find() || pattern.matcher(term.code()).find())
                .filter(term -> !term.word().equals(change.to()) && !term.code().equals(change.to()))
                .map(Term::toLine).toList());
        return "Old term: " + change.from() + "\nNew term: " + change.to()
                + (change.other().isEmpty() ? "" : "\nUnchanged spelling of the same term: " + change.other())
                + (separate.isEmpty() ? "" : "\n\nSeparate terms:\n" + separate)
                + "\n\nFiles to edit:\n" + String.join("\n", paths) + "\n";
    }

    private static void review(Project project, TermChange change, ProjectCopy.Result result) {
        String skipped = result.skipped().isEmpty() ? "" : "\n" + Texts.get("replace.kept", String.join(" / ", result.skipped()));
        String unsent = result.unsent().isEmpty() ? "" : "\n" + unsent(change, result.unsent());
        if (result.changes().isEmpty()) {
            notify(project, Texts.get("replace.none") + skipped + unsent, NotificationType.INFORMATION);
            return;
        }
        ReviewDialog dialog = new ReviewDialog(project, result);
        if (!dialog.showAndGet()) return;
        List<ProjectCopy.Change> selected = dialog.selected();
        List<String> failed = ProjectCopy.apply(project, selected, new GlossaryFollowUp(project, change));
        notify(project, (failed.isEmpty() ? Texts.get("replace.done", selected.size())
                        : Texts.get("replace.partial") + "\n" + String.join("\n", failed)) + unsent,
                failed.isEmpty() && unsent.isEmpty() ? NotificationType.INFORMATION : NotificationType.WARNING);
    }

    private static void notify(Project project, String message, NotificationType type) {
        ApplicationManager.getApplication().invokeLater(() -> Notices.create(message, type).notify(project),
                project.getDisposed());
    }
}
