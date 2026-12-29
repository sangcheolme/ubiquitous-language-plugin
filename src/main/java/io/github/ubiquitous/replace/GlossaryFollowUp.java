package io.github.ubiquitous.replace;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.project.Project;
import io.github.ubiquitous.Notices;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.List;
import java.util.function.Consumer;

/**
 * The glossary is edited before the code, so undoing the code leaves the new spelling in the glossary. Offers to make
 * them match again. The glossary is not changed without asking, because it may be a source shared with the team.
 */
final class GlossaryFollowUp implements Consumer<Boolean> {

    private final Project project;
    private final TermChange change;
    private @Nullable Notification shown;

    GlossaryFollowUp(Project project, TermChange change) {
        this.project = project;
        this.change = change;
    }

    private record Place(Term term, String column) {
    }

    @Override
    public void accept(Boolean undone) {
        String code = undone ? change.from() : change.to(), glossary = undone ? change.to() : change.from();
        // Undo is still running here
        ApplicationManager.getApplication().invokeLater(() -> offer(code, glossary), ModalityState.nonModal(), project.getDisposed());
    }

    private void offer(String code, String glossary) {
        if (shown != null) shown.expire();
        if (find(glossary) == null) return;
        shown = Notices.create(Texts.get("replace.undone", code, glossary), NotificationType.WARNING)
                .addAction(NotificationAction.createSimpleExpiring(Texts.get("replace.undone.match", code),
                        () -> ApplicationManager.getApplication().invokeLater(() -> match(code, glossary),
                                ModalityState.nonModal(), project.getDisposed())));
        shown.notify(project);
    }

    private void match(String code, String glossary) {
        Place place = find(glossary);
        if (place == null) return;
        try {
            GlossaryService.getInstance(project).update(place.term, place.column, code);
        } catch (IOException e) {
            Notices.create(e.getMessage(), NotificationType.ERROR).notify(project);
        }
    }

    /** Null when the glossary does not have this spelling, for example because the user already changed it back. */
    private @Nullable Place find(String spelling) {
        for (Term term : GlossaryService.getInstance(project).terms()) {
            for (String column : List.of(GlossaryMarkdown.CODE, GlossaryMarkdown.TERM)) {
                String other = term.get(column.equals(GlossaryMarkdown.CODE) ? GlossaryMarkdown.TERM : GlossaryMarkdown.CODE);
                if (term.get(column).equals(spelling) && (change.other().isEmpty() || other.equals(change.other()))) {
                    return new Place(term, column);
                }
            }
        }
        return null;
    }
}
