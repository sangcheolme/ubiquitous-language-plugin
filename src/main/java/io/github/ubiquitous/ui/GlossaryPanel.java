package io.github.ubiquitous.ui;

import io.github.ubiquitous.Texts;
import com.intellij.icons.AllIcons;
import com.intellij.ide.BrowserUtil;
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
import com.intellij.openapi.project.DumbAwareToggleAction;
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
import com.intellij.ui.EditorNotificationPanel;
import com.intellij.ui.PopupHandler;
import com.intellij.ui.SearchTextField;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.StatusText;
import io.github.ubiquitous.discover.TermDiscovery;
import io.github.ubiquitous.exchange.ImportPlan;
import io.github.ubiquitous.exchange.Sheet;
import io.github.ubiquitous.exchange.TermFiles;
import io.github.ubiquitous.glossary.AgentGuide;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.replace.TermChange;
import io.github.ubiquitous.replace.TermReplacer;
import io.github.ubiquitous.settings.GlossarySettings;
import io.github.ubiquitous.source.GlossarySource;
import io.github.ubiquitous.source.SourceLink;
import io.github.ubiquitous.source.SourceSync;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import javax.swing.JPanel;
import javax.swing.event.DocumentEvent;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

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
    private final EditorNotificationPanel sourceBanner = new EditorNotificationPanel(EditorNotificationPanel.Status.Info);
    private List<String> columns = List.of();
    private List<String> shownTitles = List.of();
    private List<Term> all = List.of();
    private List<Term> shown = List.of();
    private @Nullable VirtualFile file;
    private @Nullable SourceLink shownLink;

    GlossaryPanel(Project project, Disposable disposable) {
        super(true);
        this.project = project;
        this.glossary = GlossaryService.getInstance(project);

        AnAction delete = new DumbAwareAction(Texts.get("panel.delete"), null, AllIcons.General.Remove) {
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
        AnAction source = action(Texts.get("panel.source"), AllIcons.Actions.EditSource, this::openSelected);
        source.registerCustomShortcutSet(CommonShortcuts.getEditSource(), table, disposable);
        AnAction history = action(Texts.get("history.title"), AllIcons.Vcs.History, this::openHistory);
        DefaultActionGroup actions = new DefaultActionGroup(
                action(Texts.get("panel.add"), AllIcons.General.Add, this::addTerm),
                delete,
                action(Texts.get("discover.title"), AllIcons.Actions.Find, this::discover),
                action(Texts.get("command.column"), AllIcons.Nodes.DataColumn, this::addColumn),
                action(Texts.get("panel.import"), AllIcons.ToolbarDecorator.Import, this::importTerms),
                action(Texts.get("panel.export"), AllIcons.ToolbarDecorator.Export, this::exportTerms),
                sources(),
                action(Texts.get("panel.refresh"), AllIcons.Actions.Refresh, this::refreshAll),
                source,
                history,
                action(Texts.get("guide.title"), AllIcons.Actions.IntentionBulbGrey, this::addGuide));
        ActionToolbar toolbar = ActionManager.getInstance().createActionToolbar("UbiquitousLanguage", actions, true);
        toolbar.setTargetComponent(this);
        JPanel header = new JPanel(new BorderLayout());
        header.add(toolbar.getComponent(), BorderLayout.WEST);
        header.add(search, BorderLayout.CENTER);
        header.add(sourceBanner, BorderLayout.SOUTH);
        sourceBanner.createActionLabel(Texts.get("source.open"), this::openSource);
        setToolbar(header);
        setContent(new JBScrollPane(table));

        search.addDocumentListener(new DocumentAdapter() {
            @Override
            protected void textChanged(@NotNull DocumentEvent event) {
                filter();
            }
        });
        table.putClientProperty("terminateEditOnFocusLost", true);
        PopupHandler.installPopupMenu(table, new DefaultActionGroup(source, history, delete), "UbiquitousLanguagePopup");
        project.getMessageBus().connect(disposable).subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
            @Override
            public void after(@NotNull List<? extends VFileEvent> events) {
                if (events.stream().anyMatch(event -> event.getPath().endsWith(".md"))) {
                    // 다른 문서가 바뀐 것이면 입력 중이던 칸과 선택한 행을 그대로 둔다
                    ApplicationManager.getApplication().invokeLater(() -> {
                        if (outdated()) reload();
                    }, project.getDisposed());
                }
            }
        });
        project.getMessageBus().connect(disposable).subscribe(GlossarySettings.CHANGED, this::reload);
        reload();
        glossary.refresh(true);
        SourceSync.sync(project, false);
    }

    private static DumbAwareAction action(String text, Icon icon, Runnable runnable) {
        return new DumbAwareAction(text, null, icon) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent event) {
                runnable.run();
            }
        };
    }

    /** 용어 사전의 원본을 고르는 버튼. 원본은 언제나 하나다. */
    private DefaultActionGroup sources() {
        DefaultActionGroup group = new DefaultActionGroup(Texts.get("source.change"), null, AllIcons.General.Web) {
            @Override
            public AnAction @NotNull [] getChildren(AnActionEvent event) {
                List<AnAction> actions = new ArrayList<>(List.of(sourceAction(null)));
                for (GlossarySource source : GlossarySource.EP.getExtensionList()) actions.add(sourceAction(source));
                return actions.toArray(AnAction.EMPTY_ARRAY);
            }
        };
        group.setPopup(true);
        return group;
    }

    /** source가 null이면 프로젝트의 파일이다. */
    private AnAction sourceAction(@Nullable GlossarySource source) {
        return new DumbAwareToggleAction(source == null ? Texts.get("source.file") : source.name()) {
            @Override
            public boolean isSelected(@NotNull AnActionEvent event) {
                SourceLink link = glossary.link();
                return link == null ? source == null : source != null && link.sourceId().equals(source.id());
            }

            @Override
            public void setSelected(@NotNull AnActionEvent event, boolean selected) {
                if (selected) change(source);
            }

            @Override
            public @NotNull ActionUpdateThread getActionUpdateThread() {
                return ActionUpdateThread.BGT;
            }
        };
    }

    private void change(@Nullable GlossarySource source) {
        if (source != null) {
            SourceSync.connect(project, source);
        } else if (Messages.showOkCancelDialog(project, Texts.get("source.disconnect.question"), Texts.get("source.change"),
                Texts.get("source.disconnect"), Texts.get("panel.cancel"), Messages.getQuestionIcon()) == Messages.OK) {
            try {
                glossary.disconnect();
            } catch (IOException e) {
                Messages.showErrorDialog(project, e.getMessage(), Texts.get("source.change"));
            }
        }
        reload();
    }

    private void openSource() {
        try {
            SourceLink link = glossary.link();
            if (link != null) BrowserUtil.browse(link.source().url(link.location()));
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), Texts.get("source.change"));
        }
    }

    private void refreshAll() {
        refresh();
        SourceSync.sync(project, true);
    }

    /** 디스크의 최신 내용으로 다시 보여 준다. */
    private void refresh() {
        glossary.refresh(false);
        reload();
    }

    private boolean outdated() {
        SourceLink link = glossary.link();
        return !glossary.terms().equals(all) || !glossary.columns().equals(columns) || !Objects.equals(glossary.findFile(), file)
                || !columns.stream().map(glossary::title).toList().equals(shownTitles)
                || !Objects.equals(link, shownLink);
    }

    private void reload() {
        if (table.isEditing()) table.getCellEditor().cancelCellEditing();
        all = glossary.terms();
        file = glossary.findFile();
        SourceLink link = shownLink = glossary.link();
        sourceBanner.setVisible(link != null);
        if (link != null) sourceBanner.setText(Texts.get("source.banner", sourceName(link)));
        List<String> latest = glossary.columns();
        if (!latest.equals(columns)) {
            columns = latest;
        }
        // 열 구성이 같아도 파일에서 제목을 고쳤을 수 있다
        List<String> titles = columns.stream().map(glossary::title).toList();
        if (!titles.equals(shownTitles)) {
            shownTitles = titles;
            model.setColumnIdentifiers(titles.toArray());
        }
        StatusText empty = table.getEmptyText();
        empty.setText(file == null ? Texts.get("panel.no.file", glossary.path()) : Texts.get("panel.no.terms"));
        if (all.isEmpty()) empty.appendLine(Texts.get("discover.title"), SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES, event -> discover());
        filter();
    }

    static String sourceName(SourceLink link) {
        try {
            return link.source().name();
        } catch (IOException e) {
            return link.sourceId();
        }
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
        TermDialog dialog = new TermDialog(project, glossary.newTermColumns(), glossary::title,
                all.stream().map(term -> term.get(GlossaryMarkdown.TYPE)).filter(type -> !type.isEmpty()).distinct().toList());
        if (!dialog.showAndGet()) return;
        try {
            glossary.add(List.of(dialog.term()));
            reload();
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), Texts.get("panel.add"));
        }
    }

    private void update(Term term, String column, String value) {
        boolean name = column.equals(GlossaryMarkdown.TERM) || column.equals(GlossaryMarkdown.CODE);
        if (name && value.isEmpty()) {
            Messages.showErrorDialog(project, Texts.get("panel.not.empty", glossary.title(column)), Texts.get("command.edit"));
            return;
        }
        try {
            glossary.update(term, column, value);
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), Texts.get("command.edit"));
            reload();
            return;
        }
        reload();
        // find 같은 동사는 외부 라이브러리와 findBy 규칙에도 쓰이므로 프로젝트 전체에서 바꾸지 않는다
        if (!name || term.isVerb()) return;
        glossary.terms().stream().filter(now -> now.get(column).equals(value))
                // 원본에서 다른 사람이 행을 더했으면 줄 번호가 조금 달라진다
                .min(Comparator.comparingInt(now -> Math.abs(now.line() - term.line())))
                .ifPresent(now -> TermReplacer.offer(project, TermChange.of(term, column, value, now)));
    }

    private void deleteTerms() {
        List<Term> selected = Arrays.stream(table.getSelectedRows())
                .mapToObj(row -> shown.get(table.convertRowIndexToModel(row))).toList();
        if (selected.isEmpty()) return;
        String question = selected.size() == 1 ? Texts.get("panel.delete.one", selected.getFirst().word())
                : Texts.get("panel.delete.many", selected.size());
        if (Messages.showOkCancelDialog(project, question + "\n" + Texts.get("panel.delete.note"),
                Texts.get("panel.delete"), Texts.get("panel.delete.ok"), Texts.get("panel.cancel"), Messages.getQuestionIcon()) != Messages.OK) return;
        try {
            glossary.delete(selected);
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), Texts.get("panel.delete"));
        }
        reload();
    }

    private void addColumn() {
        String title = Messages.showInputDialog(project, Texts.get("panel.column.ask"),
                Texts.get("command.column"), null, "", new InputValidator() {
                    @Override
                    public boolean checkInput(String input) {
                        return !input.isBlank() && columns.stream().map(glossary::title).noneMatch(input.strip()::equals);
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
            Messages.showErrorDialog(project, e.getMessage(), Texts.get("command.column"));
        }
        reload();
    }

    private void importTerms() {
        VirtualFile file = FileChooser.chooseFile(FileChooserDescriptorFactory.singleFile()
                .withExtensionFilter(Texts.get("panel.file.filter"), TermFiles.EXTENSIONS).withTitle(Texts.get("command.import")), project, null);
        if (file != null) importFile(file.toNioPath());
    }

    void importFile(Path file) {
        try {
            refresh();
            List<Sheet> sheets = ProgressManager.getInstance().<List<Sheet>, IOException>runProcessWithProgressSynchronously(
                    () -> TermFiles.read(file), Texts.get("panel.reading"), true, project);
            if (sheets.isEmpty()) throw new IOException(Texts.get("panel.file.empty"));
            ImportDialog dialog = new ImportDialog(project, sheets, glossary.terms(), glossary.columns(), glossary::title);
            if (!dialog.showAndGet()) return;
            ImportPlan plan = dialog.plan();
            glossary.merge(plan.changes(), plan.newTerms());
            reload();
            inform(Texts.get("panel.imported", plan.newTerms().size(), plan.changes().size()));
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), Texts.get("command.import"));
        }
    }

    private void exportTerms() {
        FileSaverDescriptor descriptor = new FileSaverDescriptor(Texts.get("panel.export.title"), Texts.get("panel.export.message"));
        descriptor.withExtensionFilter(Texts.get("panel.file.filter"), "xlsx", "csv");
        VirtualFileWrapper target = FileChooserFactory.getInstance().createSaveFileDialog(descriptor, project)
                .save((VirtualFile) null, Texts.get("panel.export.file"));
        if (target != null) exportFile(target.getFile().toPath());
    }

    void exportFile(Path file) {
        try {
            refresh();
            List<List<String>> rows = new ArrayList<>(List.of(shownTitles));
            for (Term term : glossary.terms()) rows.add(columns.stream().map(term::get).toList());
            TermFiles.write(file, new Sheet(Texts.get("glossary.heading"), rows));
            inform(Texts.get("panel.exported", rows.size() - 1, file.getFileName()));
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), Texts.get("panel.export.title"));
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
            inform(Texts.get("panel.guide.added", String.join(", ", changed)));
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), Texts.get("guide.title"));
        }
    }

    private void openSelected() {
        int row = table.getSelectedRow();
        open(row < 0 ? 0 : shown.get(table.convertRowIndexToModel(row)).line());
    }

    private void discover() {
        TermDiscovery.start(project, this::reload);
    }

    private void openHistory() {
        int row = table.getSelectedRow();
        HistoryDialog.open(project, row < 0 ? null : shown.get(table.convertRowIndexToModel(row)));
    }

    private void open(int line) {
        VirtualFile file = glossary.findFile();
        if (file != null) new OpenFileDescriptor(project, file, line, 0).navigate(true);
    }
}
