package io.github.ubiquitous.action;

import io.github.ubiquitous.Notices;
import io.github.ubiquitous.ProjectFiles;
import io.github.ubiquitous.Texts;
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
import com.intellij.notification.NotificationType;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import io.github.ubiquitous.ai.AiClient;
import io.github.ubiquitous.ai.TokenUsage;
import io.github.ubiquitous.ai.Suggestion;
import io.github.ubiquitous.ai.UsageLog;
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
        // plugin.xml의 문구는 IDE 언어만 따르므로, 설정에서 고른 언어로 다시 적는다
        event.getPresentation().setText(Texts.get("action.UbiquitousLanguage.SuggestNames.text"));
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
            notify(project, Texts.get("suggest.dumb"), NotificationType.INFORMATION);
            return;
        }
        PsiDocumentManager.getInstance(project).commitAllDocuments();

        PsiElement element = NamingTarget.findElement(editor);
        if (element != null && !element.isWritable()) {
            notify(project, Texts.get("suggest.readonly"), NotificationType.WARNING);
            return;
        }
        if (ProjectFiles.isSecret(NamingTarget.contextFile(file, element).getName())) {
            notify(project, Texts.get("suggest.secret"), NotificationType.WARNING);
            return;
        }
        if (!agreed(project)) return;
        String intent = "";
        if (element == null) {
            String selected = editor.getSelectionModel().getSelectedText();
            intent = selected != null && !selected.isBlank() ? selected.strip()
                    : Messages.showInputDialog(project, Texts.get("suggest.ask"),
                    Texts.get("action.UbiquitousLanguage.SuggestNames.text"), null);
            if (intent == null || intent.isBlank()) return;
        }
        request(project, NamingTarget.of(project, editor, file, element, intent));
    }

    /** 코드를 처음 보내기 전에 무엇을 어디로 보내는지 알리고 묻는다. AI를 바꾸면 보내는 곳도 바뀌므로 다시 묻는다. */
    static boolean agreed(Project project) {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        if (settings.agreed()) return true;
        if (Messages.showYesNoDialog(project, Texts.get("consent.message", settings.provider), Texts.get("consent.title", settings.provider),
                Texts.get("consent.yes"), Texts.get("consent.no"), Messages.getQuestionIcon()) != Messages.YES) return false;
        settings.agree();
        return true;
    }

    /** 창을 바로 띄워 기다리는 중임을 보여 주고, 도착하는 대로 채운다. */
    private static void request(Project project, NamingTarget target) {
        SuggestionDialog dialog = new SuggestionDialog(project, target.request(),
                AiSettings.getInstance().getState().provider.toString());
        ProgressIndicator indicator = new EmptyProgressIndicator();
        Disposer.register(dialog.getDisposable(), indicator::cancel);
        ApplicationManager.getApplication().executeOnPooledThread(() -> load(project, target, dialog, indicator));
        if (!dialog.showAndGet()) return;

        String name = dialog.selectedName();
        List<Term> missing = dialog.missingTerms();
        if (name == null) return;
        if (!target.apply(name)) {
            notify(project, Texts.get("suggest.stale", name), NotificationType.WARNING);
        } else if (!missing.isEmpty() && target.isNamed(name)) {
            remind(project, missing);
        }
    }

    /** 사전에 없는 말이 코드에 들어갔음을 알린다. 이름을 바꾸는 흐름은 막지 않는다. */
    private static void remind(Project project, List<Term> missing) {
        String words = String.join(", ", missing.stream().map(term -> term.word() + "(" + term.code() + ")").toList());
        Notices.create(Texts.get("suggest.missing", words), NotificationType.INFORMATION)
                .addAction(NotificationAction.createSimpleExpiring(Texts.get("dialog.add"),
                        () -> ApplicationManager.getApplication().invokeLater(() -> {
                            try {
                                GlossaryService.getInstance(project).add(missing);
                                notify(project, Texts.get("suggest.added", words), NotificationType.INFORMATION);
                            } catch (IOException e) {
                                notify(project, e.getMessage(), NotificationType.ERROR);
                            }
                        }, ModalityState.nonModal(), project.getDisposed())))
                .notify(project);
    }

    /** 백그라운드에서 이름을 먼저, 이유와 용어 제안을 나중에 가져온다. 창을 닫으면 indicator가 취소된다. */
    private static void load(Project project, NamingTarget target, SuggestionDialog dialog, ProgressIndicator indicator) {
        Glossary glossary = GlossaryService.getInstance(project).glossary();
        UsageLog.Meter meter = new UsageLog.Meter(UsageLog.Feature.NAMES);
        try (AiClient.Names answer = AiClient.names(target.request(), glossary, true, meter, indicator)) {
            show(project, target, dialog, glossary, answer, meter, indicator);
        } catch (ProcessCanceledException ignored) {
            // 창을 닫았다
        } catch (ExecutionException e) {
            fail(project, dialog, e.getMessage(), NotificationType.ERROR);
        } catch (RuntimeException e) {
            // 닫지 않으면 창이 계속 기다린다. 원인은 IDE의 오류 보고에 남긴다
            fail(project, dialog, Texts.get("suggest.failed"), NotificationType.ERROR);
            throw e;
        }
    }

    private static void show(Project project, NamingTarget target, SuggestionDialog dialog, Glossary glossary, AiClient.Names answer,
                             UsageLog.Meter meter, ProgressIndicator indicator) {
        List<Suggestion.Name> all = answer.suggestion().names();
        List<Suggestion.Name> names = ReadAction.computeBlocking(() -> {
            List<Suggestion.Name> accepted = all.stream().filter(name -> target.accepts(name.name())).toList();
            if (!accepted.isEmpty()) target.remember(accepted.stream().map(Suggestion.Name::name).toList());
            return accepted;
        });
        List<Suggestion.NewTerm> newTerms = answer.suggestion().newTerms();
        if (names.isEmpty() && newTerms.isEmpty()) {
            fail(project, dialog, Texts.get("suggest.none"), NotificationType.INFORMATION);
            return;
        }
        TokenUsage first = meter.total();
        onDialog(dialog, () -> {
            dialog.showUsage(first);
            dialog.showNames(new Suggestion(names, newTerms), glossary.terms(), !answer.detailed());
        });
        if (answer.detailed()) return;
        try {
            Suggestion details = AiClient.details(target.request(), answer, names, glossary, meter, indicator);
            onDialog(dialog, () -> {
                dialog.showUsage(meter.total());
                dialog.showDetails(details);
            });
        } catch (ExecutionException e) {
            onDialog(dialog, () -> {
                dialog.showUsage(meter.total());
                dialog.showDetailsError(e.getMessage());
            });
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
        var notification = Notices.create(message, type);
        if (type == NotificationType.ERROR) {
            notification.addAction(NotificationAction.createSimple(Texts.get("settings.open"),
                    () -> ShowSettingsUtil.getInstance().showSettingsDialog(project, AiConfigurable.class)));
        }
        notification.notify(project);
    }
}
