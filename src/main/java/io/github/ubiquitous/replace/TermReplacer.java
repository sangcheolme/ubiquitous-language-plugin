package io.github.ubiquitous.replace;

import com.intellij.execution.ExecutionException;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import io.github.ubiquitous.ai.AiClient;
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
    private static final String TITLE = "용어 변경 반영";

    private TermReplacer() {
    }

    public static void offer(Project project, TermChange change) {
        new Task.Backgroundable(project, "이전 용어가 쓰인 곳 찾는 중: " + change.from()) {
            private Map<String, ProjectCopy.Source> sources = Map.of();

            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                sources = ProjectCopy.find(project, change);
            }

            @Override
            public void onSuccess() {
                if (sources.isEmpty()) return;
                if (sources.size() > MAX_FILES) {
                    TermReplacer.notify(project, "'" + change.from() + "'이(가) 나오는 파일이 " + sources.size() + "개입니다. "
                            + MAX_FILES + "개까지만 AI로 함께 바꿀 수 있어 코드는 그대로 두었습니다.", NotificationType.WARNING);
                    return;
                }
                if (Messages.showYesNoDialog(project, question(change, sources), TITLE, "AI로 수정", "사전만 수정",
                        Messages.getQuestionIcon()) == Messages.YES) edit(project, change, sources);
            }
        }.queue();
    }

    private static String question(TermChange change, Map<String, ProjectCopy.Source> sources) {
        List<String> paths = List.copyOf(sources.keySet());
        int more = paths.size() - 3;
        return "'" + change.from() + "' → '" + change.to() + "'\n이전 용어가 파일 " + paths.size() + "개에 남아 있습니다. AI로 함께 바꿀까요?\n"
                + "이 파일들이 " + AiSettings.getInstance().getState().provider + "로 전송되며, 결과는 적용 전에 확인합니다.\n\n"
                + String.join("\n", paths.subList(0, Math.min(3, paths.size()))) + (more > 0 ? "\n외 " + more + "개" : "");
    }

    private static void edit(Project project, TermChange change, Map<String, ProjectCopy.Source> sources) {
        new Task.Backgroundable(project, "AI가 용어를 바꾸는 중: " + change.from() + " → " + change.to(), true) {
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
                copy.answer(AiClient.edit(copy.dir(), prompt + "\n앞선 작업 뒤에도 이전 용어가 아래에 남아 있다. 이미 고친 파일의 선언과 맞는지 확인해"
                        + " 빠뜨린 곳은 지금 고치고, 일부러 둔 곳은 skipped에 적는다.\n" + String.join("\n", left) + "\n", indicator));
            }
            return copy.result(change.pattern());
        }
    }

    private static String prompt(TermChange change, List<String> paths, List<Term> terms) {
        Pattern pattern = change.pattern();
        // '주문'을 바꿀 때 사전에 따로 있는 '주문 상품'까지 바꾸지 않게 한다
        String separate = String.join("\n", terms.stream()
                .filter(term -> pattern.matcher(term.korean()).find() || pattern.matcher(term.english()).find())
                .filter(term -> !term.korean().equals(change.to()) && !term.english().equals(change.to()))
                .map(Term::toLine).toList());
        return "이전 용어: " + change.from() + "\n새 용어: " + change.to() + "\n바뀌지 않은 표기(같은 용어): " + change.other()
                + (separate.isEmpty() ? "" : "\n\n별개의 용어:\n" + separate)
                + "\n\n고칠 파일:\n" + String.join("\n", paths) + "\n";
    }

    private static void review(Project project, ProjectCopy.Result result) {
        String skipped = result.skipped().isEmpty() ? "" : "\n그대로 둔 곳: " + String.join(" / ", result.skipped());
        if (result.changes().isEmpty()) {
            notify(project, "AI가 바꿀 곳을 찾지 못했습니다." + skipped, NotificationType.INFORMATION);
            return;
        }
        ReviewDialog dialog = new ReviewDialog(project, result);
        if (!dialog.showAndGet()) return;
        List<ProjectCopy.Change> selected = dialog.selected();
        List<String> failed = ProjectCopy.apply(project, selected);
        notify(project, failed.isEmpty() ? "파일 " + selected.size() + "개에 용어 변경을 반영했습니다."
                        : "일부를 반영하지 못했습니다.\n" + String.join("\n", failed),
                failed.isEmpty() ? NotificationType.INFORMATION : NotificationType.WARNING);
    }

    private static void notify(Project project, String message, NotificationType type) {
        ApplicationManager.getApplication().invokeLater(() -> NotificationGroupManager.getInstance()
                .getNotificationGroup("Ubiquitous Language").createNotification(message, type).notify(project),
                project.getDisposed());
    }
}
