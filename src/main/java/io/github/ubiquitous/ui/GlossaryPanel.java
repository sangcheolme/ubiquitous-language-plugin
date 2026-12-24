package io.github.ubiquitous.ui;

import com.intellij.icons.AllIcons;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.SimpleToolWindowPanel;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.DoubleClickListener;
import com.intellij.ui.SearchTextField;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.table.JBTable;
import io.github.ubiquitous.glossary.AgentGuide;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import org.jetbrains.annotations.NotNull;

import javax.swing.Icon;
import javax.swing.JPanel;
import javax.swing.event.DocumentEvent;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.util.List;

final class GlossaryPanel extends SimpleToolWindowPanel {

    private final Project project;
    private final GlossaryService glossary;
    private final SearchTextField search = new SearchTextField(false);
    private final DefaultTableModel model = new DefaultTableModel(new Object[]{"한국어", "영어", "설명", "비권장"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JBTable table = new JBTable(model);
    private List<Term> all = List.of();
    private List<Term> shown = List.of();

    GlossaryPanel(Project project, Disposable disposable) {
        super(true);
        this.project = project;
        this.glossary = GlossaryService.getInstance(project);

        DefaultActionGroup actions = new DefaultActionGroup(
                action("용어 추가", AllIcons.General.Add, this::addTerm),
                action("새로고침", AllIcons.Actions.Refresh, this::reload),
                action("사전 파일 열기", AllIcons.Actions.EditSource, () -> open(0)),
                action("에이전트 지침 추가", AllIcons.Actions.IntentionBulb, this::addGuide));
        ActionToolbar toolbar = ActionManager.getInstance().createActionToolbar("UbiquitousLanguage", actions, true);
        toolbar.setTargetComponent(this);
        JPanel header = new JPanel(new BorderLayout());
        header.add(toolbar.getComponent(), BorderLayout.WEST);
        header.add(search, BorderLayout.CENTER);
        setToolbar(header);
        setContent(new JBScrollPane(table));

        search.addDocumentListener(new DocumentAdapter() {
            @Override
            protected void textChanged(@NotNull DocumentEvent event) {
                filter();
            }
        });
        new DoubleClickListener() {
            @Override
            protected boolean onDoubleClick(@NotNull MouseEvent event) {
                int row = table.getSelectedRow();
                if (row < 0) return false;
                open(shown.get(row).line());
                return true;
            }
        }.installOn(table);
        project.getMessageBus().connect(disposable).subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
            @Override
            public void after(@NotNull List<? extends VFileEvent> events) {
                if (events.stream().anyMatch(event -> event.getPath().endsWith(".md"))) {
                    ApplicationManager.getApplication().invokeLater(GlossaryPanel.this::reload, project.getDisposed());
                }
            }
        });
        reload();
    }

    private static DumbAwareAction action(String text, Icon icon, Runnable runnable) {
        return new DumbAwareAction(text, null, icon) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent event) {
                runnable.run();
            }
        };
    }

    private void reload() {
        all = glossary.terms();
        table.getEmptyText().setText(glossary.findFile() == null
                ? "용어 사전 파일이 없습니다. 용어를 추가하면 용어사전.md를 만듭니다." : "표시할 용어가 없습니다.");
        filter();
    }

    private void filter() {
        String query = search.getText().strip().toLowerCase();
        shown = all.stream().filter(term -> (term.korean() + "\n" + term.english() + "\n" + term.description()
                + "\n" + term.avoid()).toLowerCase().contains(query)).toList();
        model.setRowCount(0);
        for (Term term : shown) {
            model.addRow(new Object[]{term.korean(), term.english(), term.description(), term.avoid()});
        }
    }

    private void addTerm() {
        AddTermDialog dialog = new AddTermDialog(project);
        if (!dialog.showAndGet()) return;
        try {
            glossary.add(List.of(dialog.term()));
            reload();
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), "용어 추가");
        }
    }

    private void addGuide() {
        AgentGuideDialog dialog = new AgentGuideDialog(project);
        if (!dialog.showAndGet()) return;
        try {
            List<String> changed = AgentGuide.add(project, dialog.selectedFiles());
            NotificationGroupManager.getInstance().getNotificationGroup("Ubiquitous Language")
                    .createNotification("에이전트 지침을 추가했습니다: " + String.join(", ", changed),
                            NotificationType.INFORMATION).notify(project);
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), "에이전트 지침 추가");
        }
    }

    private void open(int line) {
        VirtualFile file = glossary.findFile();
        if (file != null) new OpenFileDescriptor(project, file, line, 0).navigate(true);
    }
}
