package io.github.ubiquitous.replace;

import io.github.ubiquitous.Texts;
import com.intellij.execution.ExecutionException;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import io.github.ubiquitous.ai.AiClient;
import io.github.ubiquitous.ai.TokenUsage;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.settings.AiSettings;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** 사전에서 용어를 고치면 프로젝트에도 반영할지 묻고, 승인하면 AI가 고친 결과를 보여 준 뒤 적용한다. */
public final class TermReplacer {

    /** 이보다 많으면 한 번에 고치다가 빠뜨리는 곳이 생기기 쉽다. */
    private static final int MAX_FILES = 100;
    /** AI가 빠뜨린 곳을 다시 고치게 하는 횟수. */
    private static final int RETRIES = 2;

    private TermReplacer() {
    }

    /** 용어와 코드 이름을 함께 고쳤으면 하나를 끝낸 뒤 다음을 묻는다. 같은 파일을 동시에 고치지 않게 하려는 것이다. */
    public static void offer(Project project, List<TermChange> changes) {
        if (changes.isEmpty()) return;
        offer(project, changes.getFirst(), () -> offer(project, changes.subList(1, changes.size())));
    }

    private static void offer(Project project, TermChange change, Runnable next) {
        new Task.Backgroundable(project, Texts.get("replace.searching", change.from())) {
            private Map<String, ProjectCopy.Source> sources = Map.of();

            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                sources = ProjectCopy.find(project, change);
            }

            @Override
            public void onSuccess() {
                if (sources.isEmpty()) {
                    next.run();
                    return;
                }
                if (sources.size() > MAX_FILES) {
                    TermReplacer.notify(project, Texts.get("replace.too.many", change.from(), sources.size(), MAX_FILES), NotificationType.WARNING);
                    next.run();
                    return;
                }
                if (Messages.showYesNoDialog(project, question(change, sources), Texts.get("replace.title"), Texts.get("replace.yes"), Texts.get("replace.no"),
                        Messages.getQuestionIcon()) == Messages.YES) edit(project, change, sources, next);
                else next.run();
            }
        }.queue();
    }

    private static String question(TermChange change, Map<String, ProjectCopy.Source> sources) {
        List<String> paths = List.copyOf(sources.keySet());
        int more = paths.size() - 3;
        return Texts.get("replace.question", change.from(), change.to(), paths.size(), AiSettings.getInstance().getState().provider,
                TokenUsage.rounded(sources.values().stream().mapToLong(source -> TokenUsage.estimate(source.text())).sum())) + "\n\n"
                + String.join("\n", paths.subList(0, Math.min(3, paths.size()))) + (more > 0 ? " " + Texts.get("replace.more", more) : "");
    }

    private static void edit(Project project, TermChange change, Map<String, ProjectCopy.Source> sources, Runnable next) {
        new Task.Backgroundable(project, Texts.get("replace.running", change.from(), change.to()), true) {
            private ProjectCopy.Result result;

            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                indicator.setIndeterminate(true);
                try {
                    result = TermReplacer.run(change, sources, GlossaryService.getInstance(project).terms(), indicator);
                } catch (ExecutionException | IOException e) {
                    TermReplacer.notify(project, e.getMessage(), NotificationType.ERROR);
                }
            }

            @Override
            public void onSuccess() {
                if (result != null) review(project, result);
                next.run();
            }
        }.queue();
    }

    /** 사본에서 AI를 실행하고 달라진 내용을 돌려준다. 프로젝트는 바꾸지 않는다. */
    static ProjectCopy.Result run(TermChange change, Map<String, ProjectCopy.Source> sources, List<Term> terms,
                                  ProgressIndicator indicator) throws ExecutionException, IOException {
        try (ProjectCopy copy = ProjectCopy.create(sources)) {
            String prompt = prompt(change, List.copyOf(sources.keySet()), terms);
            copy.answer(AiClient.edit(copy.dir(), prompt, indicator));
            for (int i = 0; i < RETRIES; i++) {
                List<String> left = copy.leftovers(change.pattern());
                if (left.isEmpty()) break;
                copy.answer(AiClient.edit(copy.dir(), prompt + "\nThe old term is still in the places below after the previous pass. Check them against the declarations "
                        + "you already changed, fix what was missed now, and list what you left on purpose in skipped.\n" + String.join("\n", left) + "\n", indicator));
            }
            return copy.result(change.pattern());
        }
    }

    private static String prompt(TermChange change, List<String> paths, List<Term> terms) {
        Pattern pattern = change.pattern();
        // '주문'을 바꿀 때 사전에 따로 있는 '주문 상품'까지 바꾸지 않게 한다
        String separate = String.join("\n", terms.stream()
                .filter(term -> pattern.matcher(term.word()).find() || pattern.matcher(term.code()).find())
                .filter(term -> !term.word().equals(change.to()) && !term.code().equals(change.to()))
                .map(Term::toLine).toList());
        return "Old term: " + change.from() + "\nNew term: " + change.to()
                + (change.other().isEmpty() ? "" : "\nUnchanged spelling of the same term: " + change.other())
                + (separate.isEmpty() ? "" : "\n\nSeparate terms:\n" + separate)
                + "\n\nFiles to edit:\n" + String.join("\n", paths) + "\n";
    }

    private static void review(Project project, ProjectCopy.Result result) {
        String skipped = result.skipped().isEmpty() ? "" : "\n" + Texts.get("replace.kept", String.join(" / ", result.skipped()));
        if (result.changes().isEmpty()) {
            notify(project, Texts.get("replace.none") + skipped, NotificationType.INFORMATION);
            return;
        }
        ReviewDialog dialog = new ReviewDialog(project, result);
        if (!dialog.showAndGet()) return;
        List<ProjectCopy.Change> selected = dialog.selected();
        List<String> failed = ProjectCopy.apply(project, selected);
        notify(project, failed.isEmpty() ? Texts.get("replace.done", selected.size())
                        : Texts.get("replace.partial") + "\n" + String.join("\n", failed),
                failed.isEmpty() ? NotificationType.INFORMATION : NotificationType.WARNING);
    }

    private static void notify(Project project, String message, NotificationType type) {
        ApplicationManager.getApplication().invokeLater(() -> NotificationGroupManager.getInstance()
                .getNotificationGroup("Ubiquitous Language").createNotification(message, type).notify(project),
                project.getDisposed());
    }
}
