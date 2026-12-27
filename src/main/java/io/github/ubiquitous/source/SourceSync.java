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
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.List;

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

    /** 용어 표를 고르게 하고 원본을 source로 연결한다. EDT에서 호출한다. */
    public static void connect(Project project, GlossarySource source) {
        try {
            String location = source.connect(project, null);
            if (location != null) connect(project, source, location);
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), source.name());
        }
    }

    /** 고른 용어 표의 위치와 그 안에 있는 용어의 수. */
    public record Selection(String location, int terms) {
    }

    /** 연결하지 않고 용어 표만 고르게 한다. 취소하거나 읽지 못하면 null이다. EDT에서 호출한다. */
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

    /** 고른 용어 표로 연결한다. 파일에서 없어질 내용이 있으면 먼저 묻는다. EDT에서 호출한다. */
    public static void connect(Project project, GlossarySource source, String location) {
        GlossaryService glossary = GlossaryService.getInstance(project);
        SourceDiff confirmed = null;
        boolean upload = false;
        try {
            while (true) {
                GlossarySource.Table table = read(project, source, location);
                glossary.refresh(false);
                SourceDiff diff = SourceDiff.between(glossary, table.rows());
                if (diff.isEmpty() || diff.sameAs(confirmed)) {
                    glossary.pull(source, location, upload && !diff.added().isEmpty()
                            ? glossary.upload(source, location, table, diff.newTerms()) : table.rows());
                    return;
                }
                // 묻는 동안 원본이 바뀌었을 수 있으므로 다시 읽어서, 확인한 것과 다르면 또 묻는다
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
