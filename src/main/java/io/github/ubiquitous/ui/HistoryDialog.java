package io.github.ubiquitous.ui;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.OnePixelSplitter;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.ui.table.JBTable;
import com.intellij.util.text.DateFormatUtil;
import com.intellij.util.ui.JBUI;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.history.TermHistory;
import io.github.ubiquitous.history.VersionReader;
import io.github.ubiquitous.source.SourceLink;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Action;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.ListSelectionModel;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** 용어가 언제, 누가, 왜 바뀌었는지 보여 준다. 코드를 보면서 확인할 수 있도록 다른 창을 막지 않는다. */
public final class HistoryDialog extends DialogWrapper {

    /** 버전마다 파일을 읽으므로 오래 걸리지 않을 만큼만 읽는다. */
    private static final int LIMIT = 300;

    private final List<TermHistory.Change> all;
    private final String note;
    private final int id;
    private final JBCheckBox only;
    private final DefaultTableModel model = new DefaultTableModel(new Object[]{Texts.get("history.date"), Texts.get("history.author"),
            Texts.get("history.term"), Texts.get("history.change"), Texts.get("history.message")}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JBTable table = new JBTable(model);
    private final JBTextArea details = new JBTextArea();
    private List<TermHistory.Change> shown = List.of();

    private HistoryDialog(Project project, List<TermHistory.Change> all, @Nullable Term term, int id, String note) {
        super(project, null, false, IdeModalityType.MODELESS);
        this.all = all;
        this.id = id;
        this.note = note;
        this.only = term == null ? null : new JBCheckBox(Texts.get("history.only", term.word()), true);
        setTitle(Texts.get("history.title"));
        setOKButtonText(Texts.get("history.close"));
        init();
        filter();
    }

    /** term이 있으면 그 용어의 이력만 먼저 보여 준다. */
    static void open(Project project, @Nullable Term term) {
        GlossaryService glossary = GlossaryService.getInstance(project);
        VirtualFile file = glossary.findFile();
        VersionReader reader = project.getService(VersionReader.class);
        try {
            if (file == null) throw new IOException(Texts.get("history.empty"));
            if (reader == null) throw new IOException(Texts.get("history.no.vcs"));
            String current = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(file).getText());
            List<TermHistory.Version> versions = new ArrayList<>(List.of(new TermHistory.Version(current, null, "", "")));
            // 더 오래된 버전이 있는지 알 수 있게 하나 더 읽는다
            versions.addAll(ProgressManager.getInstance().runProcessWithProgressSynchronously(
                    (ThrowableComputable<List<TermHistory.Version>, IOException>) () ->
                            reader.read(file, LIMIT + 1, ProgressManager.getInstance().getProgressIndicator()),
                    Texts.get("history.reading"), true, project));
            if (versions.size() == 1) throw new IOException(Texts.get("history.empty"));
            boolean complete = versions.size() <= LIMIT + 1;
            List<TermHistory.Change> changes = TermHistory.of(versions, complete);
            List<String> notes = new ArrayList<>();
            SourceLink link = glossary.link();
            if (link != null) notes.add(Texts.get("history.note.source", GlossaryPanel.sourceName(link)));
            if (!complete) notes.add(Texts.get("history.note.limit", LIMIT));
            int id = term == null ? -1 : GlossaryMarkdown.parse(current).stream().map(Term::line).toList().indexOf(term.line());
            new HistoryDialog(project, changes, id < 0 ? null : term, id, String.join("\n", notes)).show();
        } catch (IOException e) {
            Messages.showInfoMessage(project, e.getMessage(), Texts.get("history.title"));
        }
    }

    private void filter() {
        shown = only != null && only.isSelected() ? all.stream().filter(change -> change.id() == id).toList() : all;
        model.setRowCount(0);
        for (TermHistory.Change change : shown) {
            TermHistory.Version version = change.version();
            model.addRow(new Object[]{version.date() == null ? Texts.get("history.uncommitted") : DateFormatUtil.formatDateTime(version.date()),
                    version.author(), change.term().word(), summary(change, ", "), version.message().lines().findFirst().orElse("")});
        }
        if (!shown.isEmpty()) table.setRowSelectionInterval(0, 0);
        else details.setText("");
    }

    private static String summary(TermHistory.Change change, String separator) {
        return switch (change.kind()) {
            case ADDED -> Texts.get("history.added");
            case DELETED -> Texts.get("history.deleted");
            case EDITED -> change.fields().stream()
                    .map(field -> field.column() + ": " + shown(field.before()) + " → " + shown(field.after()))
                    .collect(Collectors.joining(separator));
        };
    }

    private static String shown(String value) {
        return value.isEmpty() ? Texts.get("history.blank") : value;
    }

    private void showDetails() {
        int row = table.getSelectedRow();
        if (row < 0) return;
        TermHistory.Change change = shown.get(table.convertRowIndexToModel(row));
        Term term = change.term();
        String text = term.word() + " (" + term.code() + ")\n" + summary(change, "\n");
        if (change.kind() != TermHistory.Kind.EDITED && !term.description().isEmpty()) text += "\n" + term.description();
        if (!change.version().message().isEmpty()) text += "\n\n" + change.version().message();
        details.setText(text);
        details.setCaretPosition(0);
    }

    @Override
    protected @NotNull JComponent createCenterPanel() {
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.getEmptyText().setText(Texts.get("history.none"));
        table.getSelectionModel().addListSelectionListener(event -> showDetails());
        int[] widths = {165, 80, 100, 325, 230};
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(JBUI.scale(widths[i]));
        details.setEditable(false);
        details.setFont(JBUI.Fonts.label());
        details.setLineWrap(true);
        details.setWrapStyleWord(true);
        details.setBorder(JBUI.Borders.empty(8));
        OnePixelSplitter splitter = new OnePixelSplitter(true, "UbiquitousLanguage.History", 0.7f);
        splitter.setFirstComponent(new JBScrollPane(table));
        splitter.setSecondComponent(new JBScrollPane(details));
        JPanel panel = new JPanel(new BorderLayout(0, JBUI.scale(8)));
        if (only != null) {
            only.addActionListener(event -> filter());
            panel.add(only, BorderLayout.NORTH);
        }
        panel.add(splitter, BorderLayout.CENTER);
        if (!note.isEmpty()) {
            JBLabel label = new JBLabel("<html>" + note.replace("\n", "<br>") + "</html>");
            label.setForeground(JBUI.CurrentTheme.ContextHelp.FOREGROUND);
            panel.add(label, BorderLayout.SOUTH);
        }
        panel.setPreferredSize(JBUI.size(900, 480));
        return panel;
    }

    @Override
    protected Action @NotNull [] createActions() {
        return new Action[]{getOKAction()};
    }

    @Override
    protected @NotNull String getDimensionServiceKey() {
        return "UbiquitousLanguage.HistoryDialog";
    }
}
