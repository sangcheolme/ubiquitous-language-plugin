package io.github.ubiquitous.source;

import com.intellij.notification.NotificationGroupManager;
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
import io.github.ubiquitous.glossary.Term;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 원본을 연결하고, 원본의 내용을 파일로 가져온다. 어떤 원본이든 같은 방식으로 다룬다. */
public final class SourceSync {

    private SourceSync() {
    }

    /** 용어 사전의 원본을 바꾼다. source가 null이면 프로젝트의 파일이다. 사용자가 취소하면 그대로 둔다. EDT에서 호출한다. */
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

    /** 용어 사전의 원본을 source로 연결한다. EDT에서 호출한다. */
    public static void connect(Project project, GlossarySource source) {
        try {
            String location = source.connect(project, null);
            if (location == null) return;
            List<List<String>> rows = ProgressManager.getInstance().runProcessWithProgressSynchronously(
                    (ThrowableComputable<List<List<String>>, IOException>) () -> source.read(location).rows(),
                    Texts.get("source.reading", source.name()), true, project);
            GlossaryService glossary = GlossaryService.getInstance(project);
            glossary.refresh(false);
            if (confirmLost(project, source, glossary.terms(), rows)) glossary.pull(source, location, rows);
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), source.name());
        }
    }

    /** 연결하면 파일의 표가 원본의 내용으로 바뀌므로, 파일에만 있던 용어가 사라진다고 먼저 알린다. */
    private static boolean confirmLost(Project project, GlossarySource source, List<Term> terms, List<List<String>> rows) {
        Set<String> kept = new HashSet<>();
        for (Term term : GlossaryMarkdown.parse(GlossaryMarkdown.replaceTables("", "", rows))) kept.add(term.word().toLowerCase());
        List<String> lost = terms.stream().map(Term::word).filter(word -> !kept.contains(word.toLowerCase())).toList();
        if (lost.isEmpty()) return true;
        String names = String.join(", ", lost.subList(0, Math.min(5, lost.size())))
                + (lost.size() > 5 ? " " + Texts.get("replace.more", lost.size() - 5) : "");
        return Messages.showOkCancelDialog(project, Texts.get("source.lost", source.name(), lost.size(), names), source.name(),
                Texts.get("source.connect.anyway"), Texts.get("panel.cancel"), Messages.getWarningIcon()) == Messages.OK;
    }

    /**
     * 연결된 원본의 내용을 백그라운드에서 가져온다. asked는 사용자가 직접 눌렀다는 뜻이다.
     * 직접 누르지 않았으면 로그인을 시키거나 창을 띄우지 않는다.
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
                if (!asked && !source.ready()) return;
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
                    // 기다리는 동안 브랜치를 바꾸거나 원본을 바꿨을 수 있다
                    if (!link.sameAs(glossary.link())) return;
                    if (glossary.copyEdited() && !confirmOverwrite(project, source, asked)) return;
                    glossary.pull(source, link.location(), rows);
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
        ApplicationManager.getApplication().invokeLater(() -> NotificationGroupManager.getInstance()
                .getNotificationGroup("Ubiquitous Language").createNotification(message, NotificationType.WARNING).notify(project), project.getDisposed());
    }
}
