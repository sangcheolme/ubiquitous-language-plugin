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

/** Suggests names for the element, the selected text or the empty spot at the caret, and applies the chosen one. */
public final class SuggestNamesAction extends AnAction {

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent event) {
        // Text from plugin.xml follows only the IDE language, so it is set again in the language chosen in the settings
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
            NamingTarget.selectWord(editor, file);
            String selected = editor.getSelectionModel().getSelectedText();
            intent = selected != null && !selected.isBlank() ? selected.strip()
                    : Messages.showInputDialog(project, Texts.get("suggest.ask"),
                    Texts.get("action.UbiquitousLanguage.SuggestNames.text"), null);
            if (intent == null || intent.isBlank()) return;
        }
        request(project, NamingTarget.of(project, editor, file, element, intent));
    }

    /**
     * Before code is sent for the first time, explains what is sent where and asks for consent. Switching the AI
     * changes the destination, so it asks again.
     */
    static boolean agreed(Project project) {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        if (settings.agreed()) return true;
        if (Messages.showYesNoDialog(project, Texts.get("consent.message", settings.provider),
                Texts.get("consent.title", settings.provider),
                Texts.get("consent.yes"), Texts.get("consent.no"), Messages.getQuestionIcon()) != Messages.YES) return false;
        settings.agree();
        return true;
    }

    /** Opens the dialog at once to show that work is in progress, then fills it in as results arrive. */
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

    /** Tells the user that a word missing from the glossary went into the code. Does not interrupt the rename. */
    private static void remind(Project project, List<Term> missing) {
        String words = words(missing);
        remind(project, missing, Texts.get("suggest.missing", words), words);
    }

    private static String words(List<Term> terms) {
        return String.join(", ", terms.stream().map(term -> term.word() + "(" + term.code() + ")").toList());
    }

    /** Shows the descriptions too, for terms the user has not seen in the suggestion dialog. */
    static void remindInFull(Project project, List<Term> missing) {
        String words = words(missing);
        String lines = String.join("\n", missing.stream().map(term -> term.word() + "(" + term.code() + ")"
                + (term.description().isEmpty() ? "" : ": " + term.description())).toList());
        remind(project, missing, Texts.get("rename.terms.found") + "\n" + lines, words);
    }

    private static void remind(Project project, List<Term> missing, String message, String words) {
        Notices.create(message, NotificationType.INFORMATION)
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

    /**
     * Loads names first, then reasons and term suggestions, in the background. Closing the dialog cancels the
     * indicator.
     */
    private static void load(Project project, NamingTarget target, SuggestionDialog dialog, ProgressIndicator indicator) {
        Glossary glossary = GlossaryService.getInstance(project).glossary();
        UsageLog.Meter meter = new UsageLog.Meter(UsageLog.Feature.NAMES);
        try (AiClient.Names answer = AiClient.names(target.request(), glossary, true, meter, indicator)) {
            show(project, target, dialog, glossary, answer, meter, indicator);
        } catch (ProcessCanceledException ignored) {
            // The dialog was closed
        } catch (ExecutionException e) {
            fail(project, dialog, e.getMessage(), NotificationType.ERROR);
        } catch (RuntimeException e) {
            // Without this the dialog would wait forever. The cause goes to the IDE's error report
            fail(project, dialog, Texts.get("suggest.failed"), NotificationType.ERROR);
            throw e;
        }
    }

    private static void show(Project project, NamingTarget target, SuggestionDialog dialog, Glossary glossary, AiClient.Names answer,
                             UsageLog.Meter meter, ProgressIndicator indicator) {
        List<Suggestion.Name> all = answer.suggestion().names();
        List<Suggestion.Name> names = ReadAction.computeBlocking(() -> {
            List<Suggestion.Name> accepted = all.stream().filter(name -> target.accepts(name.name())).toList();
            if (!accepted.isEmpty()) target.remember(accepted.stream().map(Suggestion.Name::name).toList(),
                    answer.detailed() ? answer.suggestion().newTerms() : null);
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
            ReadAction.runBlocking(() -> target.remember(names.stream().map(Suggestion.Name::name).toList(), details.newTerms()));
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
