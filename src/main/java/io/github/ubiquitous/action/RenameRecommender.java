package io.github.ubiquitous.action;

import io.github.ubiquitous.ProjectFiles;
import io.github.ubiquitous.Texts;
import com.intellij.codeInsight.completion.PlainPrefixMatcher;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupElementBuilder;
import com.intellij.codeInsight.lookup.impl.LookupImpl;
import com.intellij.execution.ExecutionException;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiNamedElement;
import io.github.ubiquitous.ai.AiClient;
import io.github.ubiquitous.ai.Suggestion;
import io.github.ubiquitous.ai.UsageLog;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.rename.RenameMarks;
import io.github.ubiquitous.settings.AiSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** Adds AI suggestions to the open Rename (⇧F6) list. Calls the AI only when this is turned on in the settings. */
public final class RenameRecommender {

    private static final Key<Boolean> QUESTION_SHOWN = Key.create("UbiquitousLanguage.renameQuestionShown");
    private static final Key<Boolean> ERROR_SHOWN = Key.create("UbiquitousLanguage.renameErrorShown");

    private RenameRecommender() {
    }

    /**
     * Whether this project should get AI suggestions in the list, or be asked about them. Without a glossary no code is
     * sent.
     */
    public static boolean isRelevant(Project project) {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        return (settings.renameAi || !settings.renameAiAnswered)
                && GlossaryService.getInstance(project).findFile() != null;
    }

    /**
     * Prepares the work to do once the list opens, or returns null when there is none. By then the IDE has cleared the
     * name and the element can be invalid, so everything needed is read here.
     */
    public static @Nullable Consumer<LookupImpl> prepare(PsiElement element) {
        Project project = element.getProject();
        if (!isRelevant(project)) return null;
        AiSettings.Data settings = AiSettings.getInstance().getState();
        // If the user switched to another AI after turning this on, ask again before sending code there
        if (!settings.renameAi || !settings.agreed()) return lookup -> ask(project);
        if (!(element instanceof PsiNamedElement named) || named.getName() == null
                || element.getContainingFile() == null || !element.isWritable()
                || ProjectFiles.isSecret(element.getContainingFile().getName())) return null;
        NamingTarget target = NamingTarget.ofRename(named);
        return lookup -> start(project, lookup, target);
    }

    private static void start(Project project, LookupImpl lookup, NamingTarget target) {
        ProgressIndicator indicator = new EmptyProgressIndicator();
        Disposer.register(lookup, indicator::cancel);
        lookup.setCalculating(true);
        // Must run after the IDE has set its default hint
        update(lookup, () -> {
            if (lookup.isCalculating()) {
                message(lookup, Texts.get("rename.loading", AiSettings.getInstance().getState().provider));
            }
        });
        ApplicationManager.getApplication().executeOnPooledThread(() -> load(project, lookup, target, indicator));
    }

    private static void load(Project project, LookupImpl lookup, NamingTarget target, ProgressIndicator indicator) {
        try {
            AiClient.Names answer = AiClient.names(target.request(), GlossaryService.getInstance(project).glossary(),
                    new UsageLog.Meter(UsageLog.Feature.RENAME), indicator);
            List<Suggestion.Name> all = answer.suggestion().names();
            List<String> names = ReadAction.computeBlocking(() -> {
                List<String> accepted = all.stream().map(Suggestion.Name::name).filter(target::accepts).toList();
                if (!accepted.isEmpty()) target.remember(accepted, answer.detailed() ? answer.suggestion().newTerms() : null);
                return accepted;
            });
            update(lookup, () -> show(lookup, target, names));
        } catch (ProcessCanceledException ignored) {
            // The list was closed
        } catch (ExecutionException e) {
            update(lookup, () -> {
                lookup.setCalculating(false);
                message(lookup, Texts.get("rename.failed"));
                lookup.refreshUi(false, false);
                // Rename is used often, so the detailed notification appears only once
                if (project.getUserData(ERROR_SHOWN) != null) return;
                project.putUserData(ERROR_SHOWN, true);
                SuggestNamesAction.notify(project, e.getMessage(), NotificationType.ERROR);
            });
        }
    }

    private static void show(LookupImpl lookup, NamingTarget target, List<String> names) {
        lookup.setCalculating(false);
        Set<String> shown = new HashSet<>(lookup.getItems().stream().map(LookupElement::getLookupString).toList());
        shown.add(target.request().currentName());
        Set<LookupElement> added = new HashSet<>();
        for (String name : names) {
            if (!shown.add(name)) continue;
            LookupElement item = LookupElementBuilder.create(name).withIcon(RenameMarks.ICON).withTypeText(RenameMarks.ai());
            added.add(item);
            lookup.addItem(item, new PlainPrefixMatcher(""));
        }
        message(lookup, added.isEmpty() ? Texts.get("rename.empty") : Texts.get("rename.done"));
        RenameMarks.finishOnSelect(lookup, added, name -> RenameNewTerms.getInstance(lookup.getProject()).chosen(target, name));
        lookup.refreshUi(false, false);
    }

    private static void message(LookupImpl lookup, String text) {
        lookup.getAdvertiser().clearAdvertisements();
        lookup.addAdvertisement(text, null);
    }

    private static void update(LookupImpl lookup, Runnable runnable) {
        ApplicationManager.getApplication().invokeLater(runnable, ModalityState.nonModal(),
                ignored -> lookup.isLookupDisposed());
    }

    /** Asks once per IDE session until the user answers. */
    private static void ask(Project project) {
        if (project.getUserData(QUESTION_SHOWN) != null) return;
        project.putUserData(QUESTION_SHOWN, true);
        AiSettings.Data settings = AiSettings.getInstance().getState();
        NotificationGroupManager.getInstance().getNotificationGroup("Ubiquitous Language Question")
                .createNotification(Texts.get("rename.question"),
                        Texts.get("rename.question.detail", settings.provider), NotificationType.INFORMATION)
                .addAction(NotificationAction.createSimpleExpiring(Texts.get("rename.on"), () -> {
                    settings.renameAi = true;
                    settings.renameAiAnswered = true;
                    settings.agree();
                    SuggestNamesAction.notify(project, Texts.get("rename.enabled"), NotificationType.INFORMATION);
                }))
                .addAction(NotificationAction.createSimpleExpiring(Texts.get("rename.off"), () -> {
                    settings.renameAi = false;
                    settings.renameAiAnswered = true;
                }))
                .notify(project);
    }
}
