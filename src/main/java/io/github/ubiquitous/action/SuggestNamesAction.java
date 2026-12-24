package io.github.ubiquitous.action;

import com.intellij.execution.ExecutionException;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.Disposer;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import io.github.ubiquitous.ai.AiClient;
import io.github.ubiquitous.ai.Suggestion;
import io.github.ubiquitous.glossary.Glossary;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.settings.AiConfigurable;
import io.github.ubiquitous.settings.AiSettings;
import io.github.ubiquitous.ui.SuggestionDialog;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.util.List;

public final class SuggestNamesAction extends AnAction {

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent event) {
        event.getPresentation().setEnabledAndVisible(event.getProject() != null
                && event.getData(CommonDataKeys.EDITOR) != null && event.getData(CommonDataKeys.PSI_FILE) != null);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent event) {
        Project project = event.getProject();
        Editor editor = event.getData(CommonDataKeys.EDITOR);
        PsiFile file = event.getData(CommonDataKeys.PSI_FILE);
        if (project == null || editor == null || file == null) return;
        if (DumbService.isDumb(project)) {
            notify(project, "인덱싱이 끝난 뒤 다시 실행하세요.", NotificationType.INFORMATION);
            return;
        }
        PsiDocumentManager.getInstance(project).commitAllDocuments();

        PsiElement element = NamingTarget.findElement(editor);
        if (element != null && !element.isWritable()) {
            notify(project, "라이브러리나 읽기 전용 파일에 선언된 이름은 바꿀 수 없습니다.", NotificationType.WARNING);
            return;
        }
        String intent = "";
        if (element == null) {
            String selected = editor.getSelectionModel().getSelectedText();
            intent = selected != null && !selected.isBlank() ? selected.strip()
                    : Messages.showInputDialog(project, "어떤 대상의 이름이 필요한가요?\n예: 회원이 강의를 신청하는 메서드",
                    "용어 사전으로 이름 추천", null);
            if (intent == null || intent.isBlank()) return;
        }
        request(project, NamingTarget.of(project, editor, file, element, intent));
    }

    /** 창을 바로 띄워 기다리는 중임을 보여 주고, 도착하는 대로 채운다. */
    private static void request(Project project, NamingTarget target) {
        SuggestionDialog dialog = new SuggestionDialog(project, target.request(),
                AiSettings.getInstance().getState().provider.toString());
        ProgressIndicator indicator = new EmptyProgressIndicator();
        Disposer.register(dialog.getDisposable(), indicator::cancel);
        ApplicationManager.getApplication().executeOnPooledThread(() -> load(project, target, dialog, indicator));
        if (!dialog.showAndGet()) return;

        List<Term> terms = dialog.selectedTerms();
        try {
            GlossaryService.getInstance(project).add(terms);
        } catch (IOException e) {
            notify(project, e.getMessage(), NotificationType.ERROR);
            return;
        }
        String name = dialog.selectedName();
        if (name != null && !target.apply(name)) {
            notify(project, "코드가 바뀌어 이름을 적용하지 못했습니다: " + name, NotificationType.WARNING);
        }
        if (!terms.isEmpty()) {
            notify(project, "용어 사전에 추가했습니다: "
                    + String.join(", ", terms.stream().map(Term::korean).toList()), NotificationType.INFORMATION);
        }
    }

    /** 백그라운드에서 이름을 먼저, 이유와 용어 제안을 나중에 가져온다. 창을 닫으면 indicator가 취소된다. */
    private static void load(Project project, NamingTarget target, SuggestionDialog dialog, ProgressIndicator indicator) {
        Glossary glossary;
        AiClient.Names answer;
        List<Suggestion.Name> names;
        try {
            glossary = GlossaryService.getInstance(project).glossary();
            answer = AiClient.names(target.request(), glossary, indicator);
            List<Suggestion.Name> all = answer.suggestion().names();
            names = ReadAction.computeBlocking(() -> {
                List<Suggestion.Name> accepted = all.stream().filter(name -> target.accepts(name.name())).toList();
                if (!accepted.isEmpty()) target.remember(accepted.stream().map(Suggestion.Name::name).toList());
                return accepted;
            });
        } catch (ProcessCanceledException e) {
            return;
        } catch (ExecutionException e) {
            fail(project, dialog, e.getMessage(), NotificationType.ERROR);
            return;
        }
        List<Suggestion.NewTerm> newTerms = answer.suggestion().newTerms();
        if (names.isEmpty() && newTerms.isEmpty()) {
            fail(project, dialog, "추천할 이름을 찾지 못했습니다.", NotificationType.INFORMATION);
            return;
        }
        onDialog(dialog, () -> dialog.showNames(new Suggestion(names, newTerms), glossary.terms(), !answer.detailed()));
        if (answer.detailed()) return;
        try {
            Suggestion details = AiClient.details(target.request(), names, glossary, indicator);
            onDialog(dialog, () -> dialog.showDetails(details));
        } catch (ProcessCanceledException ignored) {
            // 창을 닫았다
        } catch (ExecutionException e) {
            onDialog(dialog, () -> dialog.showDetailsError(e.getMessage()));
        }
    }

    private static void fail(Project project, SuggestionDialog dialog, String message, NotificationType type) {
        onDialog(dialog, () -> {
            dialog.doCancelAction();
            notify(project, message, type);
        });
    }

    private static void onDialog(SuggestionDialog dialog, Runnable update) {
        ApplicationManager.getApplication().invokeLater(update, ModalityState.any(), ignored -> dialog.isDisposed());
    }

    static void notify(Project project, String message, NotificationType type) {
        var notification = NotificationGroupManager.getInstance().getNotificationGroup("Ubiquitous Language")
                .createNotification(message, type);
        if (type == NotificationType.ERROR) {
            notification.addAction(NotificationAction.createSimple("설정 열기",
                    () -> ShowSettingsUtil.getInstance().showSettingsDialog(project, AiConfigurable.class)));
        }
        notification.notify(project);
    }
}
