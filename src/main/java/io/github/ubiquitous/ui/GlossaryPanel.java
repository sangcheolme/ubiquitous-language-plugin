package io.github.ubiquitous.ui;

import com.intellij.icons.AllIcons;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonShortcuts;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileChooser.FileChooser;
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory;
import com.intellij.openapi.fileChooser.FileChooserFactory;
import com.intellij.openapi.fileChooser.FileSaverDescriptor;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.InputValidator;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.SimpleToolWindowPanel;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.VirtualFileWrapper;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.PopupHandler;
import com.intellij.ui.SearchTextField;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.table.JBTable;
import io.github.ubiquitous.exchange.ImportPlan;
import io.github.ubiquitous.exchange.Sheet;
import io.github.ubiquitous.exchange.TermFiles;
import io.github.ubiquitous.glossary.AgentGuide;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.replace.TermChange;
import io.github.ubiquitous.replace.TermReplacer;
import org.jetbrains.annotations.NotNull;

import javax.swing.Icon;
import javax.swing.JPanel;
import javax.swing.event.DocumentEvent;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class GlossaryPanel extends SimpleToolWindowPanel {

    private final Project project;
    private final GlossaryService glossary;
    private final SearchTextField search = new SearchTextField(false);
    private final DefaultTableModel model = new DefaultTableModel() {
        @Override
        public void setValueAt(Object value, int row, int column) {
            // 저장한 뒤 파일을 다시 읽어 채우므로 여기서는 셀을 바꾸지 않는다
            Term term = shown.get(row);
            String name = columns.get(column), text = value.toString().strip();
            if (!text.equals(term.get(name))) {
                ApplicationManager.getApplication().invokeLater(() -> update(term, name, text), project.getDisposed());
            }
        }
    };
    private final JBTable table = new JBTable(model);
    private List<String> columns = List.of();
    private List<Term> all = List.of();
    private List<Term> shown = List.of();

    GlossaryPanel(Project project, Disposable disposable) {
        super(true);
        this.project = project;
        this.glossary = GlossaryService.getInstance(project);

        AnAction delete = new DumbAwareAction("용어 삭제", null, AllIcons.General.Remove) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent event) {
                deleteTerms();
            }

            @Override
            public void update(@NotNull AnActionEvent event) {
                // 셀을 고치는 중에 누른 Delete는 글자를 지우는 키다
                event.getPresentation().setEnabled(table.getSelectedRowCount() > 0 && !table.isEditing());
            }

            @Override
            public @NotNull ActionUpdateThread getActionUpdateThread() {
                return ActionUpdateThread.EDT;
            }
        };
        delete.registerCustomShortcutSet(CommonShortcuts.getDelete(), table, disposable);
        AnAction source = action("파일에서 보기", AllIcons.Actions.EditSource, this::openSelected);
        source.registerCustomShortcutSet(CommonShortcuts.getEditSource(), table, disposable);
        DefaultActionGroup actions = new DefaultActionGroup(
                action("용어 추가", AllIcons.General.Add, this::addTerm),
                delete,
                action("열 추가", AllIcons.Nodes.DataColumn, this::addColumn),
                action("파일에서 가져오기", AllIcons.ToolbarDecorator.Import, this::importTerms),
                action("파일로 내보내기", AllIcons.ToolbarDecorator.Export, this::exportTerms),
                action("새로고침", AllIcons.Actions.Refresh, this::refresh),
                source,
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
        table.putClientProperty("terminateEditOnFocusLost", true);
        PopupHandler.installPopupMenu(table, new DefaultActionGroup(source, delete), "UbiquitousLanguagePopup");
        project.getMessageBus().connect(disposable).subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
            @Override
            public void after(@NotNull List<? extends VFileEvent> events) {
                if (events.stream().anyMatch(event -> event.getPath().endsWith(".md"))) {
                    ApplicationManager.getApplication().invokeLater(GlossaryPanel.this::reload, project.getDisposed());
                }
            }
        });
        reload();
        glossary.refresh(true);
    }

    private static DumbAwareAction action(String text, Icon icon, Runnable runnable) {
        return new DumbAwareAction(text, null, icon) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent event) {
                runnable.run();
            }
        };
    }

    /** 디스크의 최신 내용으로 다시 보여 준다. */
    private void refresh() {
        glossary.refresh(false);
        reload();
    }

    private void reload() {
        if (table.isEditing()) table.getCellEditor().cancelCellEditing();
        all = glossary.terms();
        List<String> latest = glossary.columns();
        if (!latest.equals(columns)) {
            columns = latest;
            model.setColumnIdentifiers(columns.toArray());
        }
        table.getEmptyText().setText(glossary.findFile() == null
                ? "용어 사전 파일이 없습니다. 용어를 추가하면 용어사전.md를 만듭니다." : "표시할 용어가 없습니다.");
        filter();
    }

    private void filter() {
        String query = search.getText().strip().toLowerCase();
        shown = all.stream().filter(term -> columns.stream()
                .anyMatch(column -> term.get(column).toLowerCase().contains(query))).toList();
        model.setRowCount(0);
        for (Term term : shown) {
            model.addRow(columns.stream().map(term::get).toArray());
        }
    }

    private void addTerm() {
        TermDialog dialog = new TermDialog(project, glossary.newTermColumns());
        if (!dialog.showAndGet()) return;
        try {
            glossary.add(List.of(dialog.term()));
            reload();
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), "용어 추가");
        }
    }

    private void update(Term term, String column, String value) {
        boolean name = column.equals(GlossaryMarkdown.KOREAN) || column.equals(GlossaryMarkdown.ENGLISH);
        if (name && value.isEmpty()) {
            Messages.showErrorDialog(project, column + " 표기는 비워 둘 수 없습니다.", "용어 수정");
            return;
        }
        try {
            glossary.update(term, column, value);
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), "용어 수정");
        }
        reload();
        if (!name || !value.equals(glossary.terms().stream().filter(other -> other.line() == term.line())
                .findFirst().map(other -> other.get(column)).orElse(null))) return;
        boolean korean = column.equals(GlossaryMarkdown.KOREAN);
        TermReplacer.offer(project, new TermChange(term.get(column), value, korean ? term.english() : term.korean()));
    }

    private void deleteTerms() {
        List<Term> selected = Arrays.stream(table.getSelectedRows())
                .mapToObj(row -> shown.get(table.convertRowIndexToModel(row))).toList();
        if (selected.isEmpty()) return;
        String target = selected.size() == 1 ? "'" + selected.getFirst().korean() + "'" : selected.size() + "개 용어";
        if (Messages.showOkCancelDialog(project, target + "를 용어 사전에서 삭제할까요?\n코드는 바뀌지 않습니다.",
                "용어 삭제", "삭제", "취소", Messages.getQuestionIcon()) != Messages.OK) return;
        try {
            glossary.delete(selected);
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), "용어 삭제");
        }
        reload();
    }

    private void addColumn() {
        String title = Messages.showInputDialog(project, "추가할 열의 이름을 입력하세요.\n예: 담당 팀, 예시, 관련 문서",
                "열 추가", null, "", new InputValidator() {
                    @Override
                    public boolean checkInput(String input) {
                        return !input.isBlank() && !columns.contains(input.strip());
                    }

                    @Override
                    public boolean canClose(String input) {
                        return checkInput(input);
                    }
                });
        if (title == null) return;
        try {
            glossary.addColumn(title);
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), "열 추가");
        }
        reload();
    }

    private void importTerms() {
        VirtualFile file = FileChooser.chooseFile(FileChooserDescriptorFactory.singleFile()
                .withExtensionFilter("엑셀, CSV", TermFiles.EXTENSIONS).withTitle("용어 가져오기"), project, null);
        if (file != null) importFile(file.toNioPath());
    }

    void importFile(Path file) {
        try {
            refresh();
            List<Sheet> sheets = ProgressManager.getInstance().<List<Sheet>, IOException>runProcessWithProgressSynchronously(
                    () -> TermFiles.read(file), "파일 읽는 중", true, project);
            if (sheets.isEmpty()) throw new IOException("파일에 내용이 없습니다.");
            ImportDialog dialog = new ImportDialog(project, sheets, glossary.terms(), glossary.columns());
            if (!dialog.showAndGet()) return;
            ImportPlan plan = dialog.plan();
            glossary.merge(plan.changes(), plan.newTerms());
            reload();
            inform("용어 " + plan.newTerms().size() + "개를 추가하고 " + plan.changes().size() + "개를 고쳤습니다.");
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), "용어 가져오기");
        }
    }

    private void exportTerms() {
        FileSaverDescriptor descriptor = new FileSaverDescriptor("용어 내보내기", "엑셀(.xlsx) 또는 CSV 파일로 저장합니다.");
        descriptor.withExtensionFilter("엑셀, CSV", "xlsx", "csv");
        VirtualFileWrapper target = FileChooserFactory.getInstance().createSaveFileDialog(descriptor, project)
                .save((VirtualFile) null, "용어사전.xlsx");
        if (target != null) exportFile(target.getFile().toPath());
    }

    void exportFile(Path file) {
        try {
            refresh();
            List<List<String>> rows = new ArrayList<>(List.of(columns));
            for (Term term : glossary.terms()) rows.add(columns.stream().map(term::get).toList());
            TermFiles.write(file, new Sheet("용어 사전", rows));
            inform("용어 " + (rows.size() - 1) + "개를 내보냈습니다: " + file.getFileName());
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), "용어 내보내기");
        }
    }

    private void inform(String message) {
        NotificationGroupManager.getInstance().getNotificationGroup("Ubiquitous Language")
                .createNotification(message, NotificationType.INFORMATION).notify(project);
    }

    private void addGuide() {
        AgentGuideDialog dialog = new AgentGuideDialog(project);
        if (!dialog.showAndGet()) return;
        try {
            List<String> changed = AgentGuide.add(project, dialog.selectedFiles());
            inform("에이전트 지침을 추가했습니다: " + String.join(", ", changed));
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), "에이전트 지침 추가");
        }
    }

    private void openSelected() {
        int row = table.getSelectedRow();
        open(row < 0 ? 0 : shown.get(table.convertRowIndexToModel(row)).line());
    }

    private void open(int line) {
        VirtualFile file = glossary.findFile();
        if (file != null) new OpenFileDescriptor(project, file, line, 0).navigate(true);
    }
}
