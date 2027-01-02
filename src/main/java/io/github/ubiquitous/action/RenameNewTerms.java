package io.github.ubiquitous.action;

import com.intellij.codeInsight.template.Template;
import com.intellij.codeInsight.template.TemplateEditingAdapter;
import com.intellij.codeInsight.template.impl.TemplateState;
import com.intellij.execution.ExecutionException;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiNamedElement;
import com.intellij.refactoring.listeners.RefactoringEventData;
import com.intellij.refactoring.listeners.RefactoringEventListener;
import com.intellij.util.messages.MessageBusConnection;
import io.github.ubiquitous.Notices;
import io.github.ubiquitous.ProjectFiles;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.ai.AiClient;
import io.github.ubiquitous.ai.Suggestion;
import io.github.ubiquitous.ai.UsageLog;
import io.github.ubiquitous.discover.Vocabulary;
import io.github.ubiquitous.glossary.Glossary;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.NameTerms;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.settings.AiSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * After an AI suggestion chosen in the list of Rename (⇧F6) or of an extracted name is applied, tells the user about
 * terms missing from the glossary. Names typed by hand are not checked, and the AI is asked only when the user presses
 * the button.
 */
@Service(Service.Level.PROJECT)
public final class RenameNewTerms implements Disposable {

    /**
     * Common words that rarely need an agreement. Words that are often business terms, such as price or address, are left
     * out. Find Terms does not use this list, because it would cut names such as PasswordPolicy.
     */
    private static final Set<String> COMMON = Set.of(("""
            email password username nickname phone login logout token session active inactive enabled disabled valid invalid visible
            hidden selected popular recent latest available empty total average today day days week month year hour minute second
            image photo video link label same different only already before after between without via per over under above below
            """).strip().split("\\s+"));

    private final Project project;
    /** Words already reported. Each is reported once until the IDE restarts. Used on the EDT only. */
    private final Set<String> told = new HashSet<>();
    private @Nullable MessageBusConnection waiting;

    public RenameNewTerms(Project project) {
        this.project = project;
    }

    public static RenameNewTerms getInstance(Project project) {
        return project.getService(RenameNewTerms.class);
    }

    /** Reads what is needed now, because the element can be invalid once the IDE has cleared the name. */
    public static Consumer<String> prepare(PsiElement element) {
        if (!(element instanceof PsiNamedElement named) || named.getName() == null || element.getContainingFile() == null
                || ProjectFiles.isSecret(element.getContainingFile().getName())) return name -> { };
        NamingTarget target = NamingTarget.ofRename(named);
        RenameNewTerms terms = getInstance(element.getProject());
        return name -> terms.chosen(target, name);
    }

    /** Call this right before the rename. It can still be cancelled or stopped by a conflict, so this waits for its end. */
    void chosen(NamingTarget target, String name) {
        stopWaiting();
        MessageBusConnection connection = project.getMessageBus().connect(this);
        waiting = connection;
        connection.subscribe(RefactoringEventListener.REFACTORING_EVENT_TOPIC, new RefactoringEventListener() {
            @Override
            public void refactoringDone(@NotNull String refactoringId, @Nullable RefactoringEventData afterData) {
                stopWaiting();
                PsiElement element = afterData == null ? null : afterData.getUserData(RefactoringEventData.PSI_ELEMENT_KEY);
                if (!(element instanceof PsiNamedElement named) || !name.equals(named.getName())) return;
                ApplicationManager.getApplication().invokeLater(() -> renamed(target, name, target.newTerms(name)),
                        ModalityState.nonModal(),
                        project.getDisposed());
            }
        });
    }

    /**
     * Call this right before an extracted name is entered. Nothing else is renamed, so it is in use once the template ends.
     * {@code received} is null when the AI was not asked about missing terms.
     */
    void extracted(NamingTarget target, String name, TemplateState state, @Nullable List<Suggestion.NewTerm> received) {
        state.addTemplateStateListener(new TemplateEditingAdapter() {
            @Override
            public void templateFinished(@NotNull Template template, boolean brokenOff) {
                if (brokenOff) return;
                ApplicationManager.getApplication().invokeLater(() -> renamed(target, name, received), ModalityState.nonModal(),
                        project.getDisposed());
            }
        });
    }

    private void stopWaiting() {
        if (waiting != null) waiting.disconnect();
        waiting = null;
    }

    private void renamed(NamingTarget target, String name, @Nullable List<Suggestion.NewTerm> received) {
        GlossaryService service = GlossaryService.getInstance(project);
        if (received != null) {
            List<Term> missing = missing(name, received, service.terms()).stream().filter(term -> tell(term.code())).toList();
            if (!missing.isEmpty()) SuggestNamesAction.remindInFull(project, missing);
            return;
        }
        // Without a glossary every word would be missing
        if (service.findFile() == null) return;
        String kind = target.request().kind().toLowerCase(Locale.ROOT);
        List<String> words = NameTerms.unknown(name, kind.contains("method") || kind.contains("function"), service.terms(),
                RenameNewTerms::ordinary).stream().filter(this::tell).toList();
        if (words.isEmpty()) return;
        Notices.create(Texts.get("rename.terms.unknown", String.join(", ", words)), NotificationType.INFORMATION)
                .addAction(NotificationAction.createSimpleExpiring(Texts.get("rename.terms.draft"),
                        () -> ApplicationManager.getApplication().invokeLater(() -> draft(target, name, words), ModalityState.nonModal(),
                                project.getDisposed())))
                .notify(project);
    }

    static boolean ordinary(String word) {
        return Vocabulary.technical(word) || COMMON.contains(word) || word.matches("[0-9]+");
    }

    private boolean tell(String word) {
        return told.add(word.toLowerCase(Locale.ROOT));
    }

    private void draft(NamingTarget target, String name, List<String> words) {
        // The user may have switched to another AI since the names arrived
        if (!SuggestNamesAction.agreed(project)) return;
        new Task.Backgroundable(project, Texts.get("rename.terms.loading", AiSettings.getInstance().getState().provider), true) {
            private List<Term> missing = List.of();
            private String error;

            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                indicator.setIndeterminate(true);
                Glossary glossary = GlossaryService.getInstance(project).glossary();
                try {
                    missing = missing(name, AiClient.newTerms(target.request(), name, words, glossary,
                            new UsageLog.Meter(UsageLog.Feature.RENAME), indicator), glossary.terms());
                } catch (ExecutionException e) {
                    error = e.getMessage();
                }
            }

            @Override
            public void onSuccess() {
                if (error != null) SuggestNamesAction.notify(project, error, NotificationType.ERROR);
                else if (missing.isEmpty()) {
                    SuggestNamesAction.notify(project, Texts.get("rename.terms.none", name), NotificationType.INFORMATION);
                } else SuggestNamesAction.remindInFull(project, missing);
            }
        }.queue();
    }

    /** The suggested terms that this name uses. The user may have added some of them in the meantime. */
    private static List<Term> missing(String name, List<Suggestion.NewTerm> suggested, List<Term> glossary) {
        return suggested.stream().map(term -> NameTerms.spelled(name, Term.of(term.type(), term.word(), term.code(), term.description())))
                .filter(Objects::nonNull)
                .filter(term -> glossary.stream().noneMatch(known -> known.word().equalsIgnoreCase(term.word())
                        || known.code().equalsIgnoreCase(term.code()))).toList();
    }

    @TestOnly
    void clear() {
        told.clear();
        stopWaiting();
    }

    @Override
    public void dispose() {
    }
}
