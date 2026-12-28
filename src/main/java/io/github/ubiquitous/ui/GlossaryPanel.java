package io.github.ubiquitous.ui;

import io.github.ubiquitous.Notices;
import io.github.ubiquitous.Texts;
import com.intellij.icons.AllIcons;
import com.intellij.ide.BrowserUtil;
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
import com.intellij.ui.DoubleClickListener;
import com.intellij.ui.EditorNotificationPanel;
import com.intellij.ui.OnePixelSplitter;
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
import io.github.ubiquitous.glossary.NamingRules;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.history.VersionReader;
import io.github.ubiquitous.replace.TermChange;
import io.github.ubiquitous.replace.TermReplacer;
import io.github.ubiquitous.settings.GlossarySettings;
import io.github.ubiquitous.source.GlossarySource;
import io.github.ubiquitous.source.SourceLink;
import io.github.ubiquitous.source.SourceSync;
import io.github.ubiquitous.usage.TermUsages;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import javax.swing.JPanel;
import javax.swing.event.DocumentEvent;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** The glossary tool window: the table of terms, its toolbar and search, and the details of the selected term. */
final class GlossaryPanel extends SimpleToolWindowPanel {

    /** Longer values are cut off in the table. */
    private static final int LONG = 40;

    private final Project project;
    private final GlossaryService glossary;
    private final SearchTextField search = new SearchTextField(false);
    private final DefaultTableModel model = new DefaultTableModel() {
        @Override
        public void setValueAt(Object value, int row, int column) {
            // The table is filled from the file again after saving, so the cell is not changed here
            Term term = shown.get(row);
            String name = columns.get(column), text = value.toString().strip();
            if (!text.equals(term.get(name))) {
                ApplicationManager.getApplication().invokeLater(() -> update(term, Map.of(name, text)), project.getDisposed());
            }
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return !isLong(row, column);
        }
    };
    private final JBTable table = new JBTable(model);
    private final EditorNotificationPanel sourceBanner = new EditorNotificationPanel(EditorNotificationPanel.Status.Info);
    private final EditorNotificationPanel unreadBanner = new EditorNotificationPanel(EditorNotificationPanel.Status.Warning);
    /**
     * Opens the details below when a term is first selected. Opening and closing on every selection would move the
     * table and make double-clicks miss.
     */
    private final OnePixelSplitter splitter = new OnePixelSplitter(true, "UbiquitousLanguage.Detail", 0.6f);
    private final TermDetailPanel detail;
    private boolean filtering;
    private List<String> columns = List.of();
    private List<String> shownTitles = List.of();
    private List<Term> all = List.of();
    private List<Term> shown = List.of();
    /** The names of the terms not found in the code while only those are shown, or null when all are shown. */
    private @Nullable Set<String> unused;
    private @Nullable VirtualFile file;
    private @Nullable SourceLink shownLink;
    private int shownUnread;

    GlossaryPanel(Project project, Disposable disposable) {
        super(true);
        this.project = project;
        this.glossary = GlossaryService.getInstance(project);
        detail = new TermDetailPanel(project, this::update, this::select);

        AnAction delete = new DumbAwareAction(Texts.get("panel.delete"), null, AllIcons.General.Remove) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent event) {
                deleteTerms();
            }

            @Override
            public void update(@NotNull AnActionEvent event) {
                // While a cell is being edited, Delete removes text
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
        AnAction usages = new DumbAwareAction(Texts.get("usage.find"), null, AllIcons.Actions.ShowCode) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent event) {
                TermUsages.show(project, selected());
            }

            @Override
            public void update(@NotNull AnActionEvent event) {
                event.getPresentation().setEnabled(table.getSelectedRowCount() > 0);
            }

            @Override
            public @NotNull ActionUpdateThread getActionUpdateThread() {
                return ActionUpdateThread.EDT;
            }
        };
        AnAction history = action(Texts.get("history.title"), AllIcons.Vcs.History, this::openHistory);
        DefaultActionGroup actions = new DefaultActionGroup(
                action(Texts.get("panel.add"), AllIcons.General.Add, this::addTerm),
                delete,
                action(Texts.get("discover.title"), AllIcons.Actions.Find, this::discover),
                action(Texts.get("command.column"), AllIcons.Nodes.DataColumn, this::addColumn),
                action(Texts.get("rules.title"), AllIcons.Actions.ListFiles, this::editRules),
                action(Texts.get("panel.import"), AllIcons.ToolbarDecorator.Import, this::importTerms),
                action(Texts.get("panel.export"), AllIcons.ToolbarDecorator.Export, this::exportTerms),
                sources(),
                action(Texts.get("panel.refresh"), AllIcons.Actions.Refresh, this::refreshAll),
                source,
                usages,
                unusedOnly(),
                history,
                action(Texts.get("guide.title"), AllIcons.Actions.IntentionBulbGrey, this::addGuide));
        ActionToolbar toolbar = ActionManager.getInstance().createActionToolbar("UbiquitousLanguage", actions, true);
        toolbar.setTargetComponent(this);
        JPanel header = new JPanel(new BorderLayout());
        // In one row with the search field, the buttons would take all the space of a narrow window
        header.add(toolbar.getComponent(), BorderLayout.NORTH);
        header.add(search, BorderLayout.CENTER);
        JPanel banners = new JPanel(new BorderLayout());
        banners.add(sourceBanner, BorderLayout.NORTH);
        banners.add(unreadBanner, BorderLayout.SOUTH);
        header.add(banners, BorderLayout.SOUTH);
        sourceBanner.createActionLabel(Texts.get("source.open"), this::openSource);
        setToolbar(header);
        splitter.setFirstComponent(new JBScrollPane(table));
        setContent(splitter);
        table.getSelectionModel().addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting() && !filtering) showDetail(false);
        });

        search.addDocumentListener(new DocumentAdapter() {
            @Override
            protected void textChanged(@NotNull DocumentEvent event) {
                filter();
            }
        });
        table.putClientProperty("terminateEditOnFocusLost", true);
        new DoubleClickListener() {
            @Override
            protected boolean onDoubleClick(@NotNull MouseEvent event) {
                int row = table.rowAtPoint(event.getPoint()), column = table.columnAtPoint(event.getPoint());
                if (row < 0 || column < 0) return false;
                row = table.convertRowIndexToModel(row);
                column = table.convertColumnIndexToModel(column);
                if (!isLong(row, column)) return false;
                detail.edit(columns.get(column));
                return true;
            }
        }.installOn(table);
        PopupHandler.installPopupMenu(table, new DefaultActionGroup(source, usages, history, delete), "UbiquitousLanguagePopup");
        project.getMessageBus().connect(disposable).subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
            @Override
            public void after(@NotNull List<? extends VFileEvent> events) {
                if (events.stream().anyMatch(event -> event.getPath().endsWith(".md"))) {
                    // If another document changed, keep the cell being edited and the selected row
                    ApplicationManager.getApplication().invokeLater(() -> {
                        if (outdated()) reload();
                    }, project.getDisposed());
                }
            }
        });
        project.getMessageBus().connect(disposable).subscribe(GlossarySettings.CHANGED, this::reload);
        project.getMessageBus().connect(disposable).subscribe(VersionReader.BRANCH_CHANGED,
                () -> ApplicationManager.getApplication().invokeLater(detail::refresh, project.getDisposed()));
        reload();
        glossary.refresh(true);
        SourceSync.sync(project, false);
    }

    private void editRules() {
        glossary.refresh(false);
        String before = glossary.rules();
        RulesDialog dialog = new RulesDialog(project, NamingRules.toLines(before));
        if (!dialog.showAndGet() || !dialog.changed()) return;
        try {
            glossary.updateRules(before, NamingRules.toList(dialog.text()));
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), Texts.get("rules.title"));
        }
        reload();
    }

    /** Checks whether this window can close. Asks whether to save if the details have unsaved edits. */
    boolean canClose() {
        return detail.canClose();
    }

    private static DumbAwareAction action(String text, Icon icon, Runnable runnable) {
        return new DumbAwareAction(text, null, icon) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent event) {
                runnable.run();
            }
        };
    }

    /** The button for choosing the glossary source. There is always exactly one. */
    private DefaultActionGroup sources() {
        DefaultActionGroup group = new DefaultActionGroup(Texts.get("source.change"), null, AllIcons.General.Web) {
            @Override
            public AnAction @NotNull [] getChildren(AnActionEvent event) {
                List<AnAction> actions = new ArrayList<>(List.of(sourceAction(null)));
                SourceLink link = glossary.link();
                for (GlossarySource source : GlossarySource.available(link == null ? null : link.sourceId()))
                    actions.add(sourceAction(source));
                return actions.toArray(AnAction.EMPTY_ARRAY);
            }
        };
        group.setPopup(true);
        return group;
    }

    /** A null {@code source} is the project's file. */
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
        SourceSync.change(project, source);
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
        detail.refresh();
        SourceSync.sync(project, true);
    }

    /** Shows the latest content from disk. */
    private void refresh() {
        glossary.refresh(false);
        reload();
    }

    private boolean outdated() {
        SourceLink link = glossary.link();
        return !glossary.terms().equals(all) || !glossary.columns().equals(columns) || !Objects.equals(glossary.findFile(), file)
                || !columns.stream().map(glossary::title).toList().equals(shownTitles)
                || !Objects.equals(link, shownLink) || glossary.unread() != shownUnread;
    }

    private void reload() {
        if (table.isEditing()) table.getCellEditor().cancelCellEditing();
        all = glossary.terms();
        file = glossary.findFile();
        SourceLink link = shownLink = glossary.link();
        sourceBanner.setVisible(link != null);
        if (link != null) sourceBanner.setText(Texts.get("source.banner", sourceName(link)));
        shownUnread = glossary.unread();
        unreadBanner.setVisible(shownUnread > 0);
        unreadBanner.setText(Texts.get("panel.unread", shownUnread));
        List<String> latest = glossary.columns();
        if (!latest.equals(columns)) {
            columns = latest;
        }
        // The columns may be the same although their titles were edited in the file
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

    /** Values that are hard to edit in a narrow cell are edited in the details. */
    private boolean isLong(int row, int column) {
        String text = shown.get(row).get(columns.get(column));
        return text.length() > LONG || text.contains("\n");
    }

    private void select(Term term) {
        int row = shown.stream().map(GlossaryPanel::key).toList().indexOf(key(term));
        if (row < 0) table.clearSelection();
        else table.setRowSelectionInterval(table.convertRowIndexToView(row), table.convertRowIndexToView(row));
    }

    /** With {@code same}, the selected term is unchanged and only the table was filled again. */
    private void showDetail(boolean same) {
        List<Term> selected = selected();
        if (selected.size() == 1 && splitter.getSecondComponent() == null) {
            splitter.setSecondComponent(detail);
            // Keep a row selected near the bottom from being hidden by the details
            ApplicationManager.getApplication().invokeLater(() -> {
                int row = table.getSelectedRow();
                if (row >= 0) table.scrollRectToVisible(table.getCellRect(row, 0, true));
            }, project.getDisposed());
        }
        detail.show(selected.size() == 1 ? selected.getFirst() : null, same);
    }

    private void filter() {
        List<Term> selected = selected();
        String query = search.getText().strip().toLowerCase(Locale.ROOT);
        shown = all.stream().filter(term -> columns.stream()
                .anyMatch(column -> term.get(column).toLowerCase(Locale.ROOT).contains(query)))
                .filter(term -> unused == null || unused.contains(key(term))).toList();
        filtering = true;
        try {
            model.setRowCount(0);
            for (Term term : shown) {
                model.addRow(columns.stream().map(column -> GlossaryMarkdown.oneLine(term.get(column))).toArray());
            }
            // Look for the same name first; if the name was edited, select the term on the same line
            for (Term term : selected) {
                int row = shown.stream().map(GlossaryPanel::key).toList().indexOf(key(term));
                if (row < 0) row = shown.stream().map(Term::line).toList().indexOf(term.line());
                if (row >= 0) table.addRowSelectionInterval(table.convertRowIndexToView(row), table.convertRowIndexToView(row));
            }
        } finally {
            filtering = false;
        }
        showDetail(true);
    }

    /** Line numbers change when the table is read again, so terms are remembered by name. */
    private static String key(Term term) {
        return term.word() + "\n" + term.code();
    }

    private AnAction unusedOnly() {
        return new DumbAwareToggleAction(Texts.get("usage.unused"), null, AllIcons.General.Filter) {
            private boolean scanning;

            @Override
            public boolean isSelected(@NotNull AnActionEvent event) {
                return unused != null || scanning;
            }

            @Override
            public void setSelected(@NotNull AnActionEvent event, boolean selected) {
                if (scanning) return;
                if (!selected) {
                    showUnused(null);
                    return;
                }
                scanning = true;
                TermUsages.unused(project, terms -> {
                    scanning = false;
                    showUnused(terms);
                }, () -> scanning = false);
            }

            @Override
            public @NotNull ActionUpdateThread getActionUpdateThread() {
                return ActionUpdateThread.EDT;
            }
        };
    }

    /** Shows only {@code terms}, or all terms again when null. */
    void showUnused(@Nullable List<Term> terms) {
        if (terms != null && terms.isEmpty()) {
            inform(Texts.get("usage.all.used"));
            return;
        }
        unused = terms == null ? null : terms.stream().map(GlossaryPanel::key).collect(Collectors.toSet());
        if (table.isEditing()) table.getCellEditor().cancelCellEditing();
        filter();
    }

    private void addTerm() {
        TermDialog dialog = new TermDialog(project, glossary.newTermColumns(), glossary::title, glossary.types());
        if (!dialog.showAndGet()) return;
        try {
            glossary.add(List.of(dialog.term()));
            reload();
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), Texts.get("panel.add"));
        }
    }

    /** Returns true when it was saved. */
    private boolean update(Term term, Map<String, String> changes) {
        List<String> names = Stream.of(GlossaryMarkdown.CODE, GlossaryMarkdown.TERM).filter(changes::containsKey).toList();
        for (String name : names) {
            if (!changes.get(name).isEmpty()) continue;
            Messages.showErrorDialog(project, Texts.get("panel.not.empty", glossary.title(name)), Texts.get("command.edit"));
            return false;
        }
        try {
            glossary.update(term, changes);
        } catch (IOException e) {
            Messages.showErrorDialog(project, e.getMessage(), Texts.get("command.edit"));
            reload();
            return false;
        }
        detail.saved();
        reload();
        // Verbs such as find are also used by libraries and in findBy conventions, so they are not replaced across the
        // project
        if (names.isEmpty() || term.isVerb()) return true;
        glossary.terms().stream().filter(now -> names.stream().allMatch(name -> now.get(name).equals(changes.get(name))))
                // If someone added rows in the source, line numbers differ slightly
                .min(Comparator.comparingInt(now -> Math.abs(now.line() - term.line())))
                .ifPresent(now -> TermReplacer.offer(project, names.stream().map(name -> TermChange.of(term, name, changes.get(name), now))
                        // If the code name stays and contains the old term, places to change and to keep cannot be told
                        // apart
                        .filter(change -> !now.code().equals(term.code()) || !change.pattern().matcher(now.code()).find()).toList()));
        return true;
    }

    private List<Term> selected() {
        return Arrays.stream(table.getSelectedRows()).mapToObj(row -> shown.get(table.convertRowIndexToModel(row))).toList();
    }

    private void deleteTerms() {
        List<Term> selected = selected();
        if (selected.isEmpty()) return;
        String question = selected.size() == 1 ? Texts.get("panel.delete.one", selected.getFirst().word())
                : Texts.get("panel.delete.many", selected.size());
        if (Messages.showOkCancelDialog(project, question + "\n" + Texts.get("panel.delete.note"),
                Texts.get("panel.delete"), Texts.get("panel.delete.ok"), Texts.get("panel.cancel"),
                Messages.getQuestionIcon()) != Messages.OK) return;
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
                .withExtensionFilter(Texts.get("panel.file.filter"), TermFiles.EXTENSIONS).withTitle(Texts.get("command.import")),
                project, null);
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
        Notices.create(message, NotificationType.INFORMATION).notify(project);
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
