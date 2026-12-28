package io.github.ubiquitous.source;

import io.github.ubiquitous.Notices;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.ThrowableComputable;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.GlossaryService;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.List;

/** Links a source and fetches its content into the file. All sources are handled the same way. */
public final class SourceSync {

    private SourceSync() {
    }

    /**
     * Changes the source of the glossary. A null {@code source} is the project's file. Nothing changes when the user
     * cancels. Call this on the EDT.
     */
    public static void change(Project project, @Nullable GlossarySource source) {
        if (source != null) {
            connect(project, source);
        } else if (Messages.showOkCancelDialog(project, Texts.get("source.disconnect.question"), Texts.get("source.change"),
                Texts.get("source.disconnect"), Texts.get("panel.cancel"), Messages.getQuestionIcon()) == Messages.OK) {
            try {
                GlossaryService.getInstance(project).disconnect();
            } catch (IOException e) {
                Messages.showErrorDialog(project, e.getMessage(), Texts.get("source.change"));
            }
        }
    }

    /** Lets the user choose a glossary table and links {@code source}. Call this on the EDT. */
    public static void connect(Project project, GlossarySource source) {
        try {
            String location = source.connect(project, null);
            if (location != null) connect(project, source, location);
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), source.name());
        }
    }

    /** The location of the chosen glossary table and the number of terms in it. */
    public record Selection(String location, int terms) {
    }

    /**
     * Lets the user choose a glossary table without linking it. Returns null when cancelled or unreadable. Call this on
     * the EDT.
     */
    public static @Nullable Selection choose(Project project, GlossarySource source) {
        try {
            String location = source.connect(project, null);
            if (location == null) return null;
            List<List<String>> rows = read(project, source, location).rows();
            return new Selection(location, GlossaryMarkdown.parse(GlossaryMarkdown.replaceTables("", "", rows)).size());
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), source.name());
            return null;
        }
    }

    /** Links the chosen glossary table. Asks first if content would disappear from the file. Call this on the EDT. */
    public static void connect(Project project, GlossarySource source, String location) {
        GlossaryService glossary = GlossaryService.getInstance(project);
        SourceDiff confirmed = null;
        boolean upload = false;
        try {
            while (true) {
                GlossarySource.Table table = read(project, source, location);
                glossary.refresh(false);
                glossary.checkConflicts();
                SourceDiff diff = SourceDiff.between(glossary, table.rows());
                if (diff.isEmpty() || diff.sameAs(confirmed)) {
                    glossary.pull(source, location, upload && !diff.added().isEmpty()
                            ? glossary.upload(source, location, table, diff.newTerms()) : table.rows(), true);
                    return;
                }
                // The source may have changed while the user was asked, so read again and ask again if it differs from
                // what was confirmed
                ConnectDialog.Answer answer = ConnectDialog.ask(project, source, diff, glossary::title);
                if (answer == ConnectDialog.Answer.CANCEL) return;
                upload = answer == ConnectDialog.Answer.UPLOAD;
                confirmed = diff;
            }
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), source.name());
        }
    }

    private static GlossarySource.Table read(Project project, GlossarySource source, String location) throws IOException {
        return ProgressManager.getInstance().runProcessWithProgressSynchronously(
                (ThrowableComputable<GlossarySource.Table, IOException>) () -> source.read(location),
                Texts.get("source.reading", source.name()), true, project);
    }

    /**
     * Fetches the linked source in the background. {@code asked} means the user requested it; otherwise no sign-in or
     * window is shown.
     */
    public static void sync(Project project, boolean asked) {
        GlossaryService glossary = GlossaryService.getInstance(project);
        SourceLink link = glossary.link();
        if (link == null) return;
        GlossarySource source;
        try {
            source = link.source();
        } catch (IOException e) {
            warn(project, e.getMessage());
            return;
        }
        new Task.Backgroundable(project, Texts.get("source.reading", source.name()), true) {
            private List<List<String>> rows;
            private IOException error;

            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                if (!asked && !source.ready(link.location())) return;
                try {
                    rows = source.read(link.location()).rows();
                } catch (IOException e) {
                    error = e;
                }
            }

            @Override
            public void onSuccess() {
                try {
                    if (error != null) throw error;
                    if (rows == null) return;
                    glossary.refresh(false);
                    // The branch or the source may have changed while waiting
                    if (!link.sameAs(glossary.link())) return;
                    glossary.checkConflicts();
                    if (glossary.copyEdited() && !confirmOverwrite(project, source, asked)) return;
                    glossary.pull(source, link.location(), rows, asked);
                } catch (GlossarySource.AccessRequiredException e) {
                    if (asked) reconnect(project, source, link);
                    else warn(project, e.getMessage());
                } catch (IOException e) {
                    warn(project, e.getMessage());
                }
            }
        }.queue();
    }

    private static void reconnect(Project project, GlossarySource source, SourceLink link) {
        try {
            if (source.connect(project, link.location()) != null) sync(project, true);
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), source.name());
        }
    }

    private static boolean confirmOverwrite(Project project, GlossarySource source, boolean asked) {
        if (!asked) {
            warn(project, Texts.get("source.edited", source.name()));
            return false;
        }
        return Messages.showOkCancelDialog(project, Texts.get("source.edited.question", source.name()), source.name(),
                Texts.get("source.overwrite", source.name()), Texts.get("panel.cancel"), Messages.getWarningIcon()) == Messages.OK;
    }

    public static void warn(Project project, String message) {
        ApplicationManager.getApplication().invokeLater(() -> Notices.create(message, NotificationType.WARNING).notify(project),
                project.getDisposed());
    }
}
