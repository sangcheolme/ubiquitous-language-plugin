package io.github.ubiquitous.ui;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.OnePixelSplitter;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.render.RenderingUtil;
import com.intellij.ui.table.JBTable;
import com.intellij.util.text.DateFormatUtil;
import com.intellij.util.ui.HTMLEditorKitBuilder;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.history.TermHistory;
import io.github.ubiquitous.history.TermHistory.Change;
import io.github.ubiquitous.history.VersionReader;
import org.jetbrains.annotations.Nullable;

import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.event.HyperlinkEvent;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.event.ActionEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.stream.Collectors;

/** Git Log처럼 변경을 한 줄씩 늘어놓고, 고른 변경의 자세한 내용을 옆이나 아래에 보여 준다. 커밋을 누르면 Git Log에서 연다. */
final class HistoryView extends JPanel {

    private enum Column {
        TERM("history.term", 100), CHANGE("history.change", 300), MESSAGE("history.message", 230),
        AUTHOR("history.author", 75), DATE("history.date", 160), COMMIT("history.commit", 80);

        final String title;
        final int width;

        Column(String title, int width) {
            this.title = title;
            this.width = width;
        }
    }

    private final Project project;
    private final List<Column> columns;
    private final Model model = new Model();
    private final JBTable table = new JBTable();
    private final JEditorPane details = page();
    private final Hint note = new Hint("", 300);
    private List<Change> shown = List.of();

    /** wide이면 여러 용어를 함께 보여 주는 넓은 창이다. 아니면 한 용어의 이력을 좁은 창에 보여 준다. */
    HistoryView(Project project, boolean wide) {
        super(new BorderLayout());
        this.project = project;
        columns = wide ? List.of(Column.values()) : List.of(Column.CHANGE, Column.AUTHOR, Column.DATE, Column.COMMIT);
        table.setModel(model);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setShowGrid(false);
        table.setRowHeight(JBUI.scale(24));
        table.getEmptyText().setText(Texts.get("history.none"));
        table.setDefaultRenderer(Object.class, new Renderer());
        for (int i = 0; i < columns.size(); i++) {
            Column column = columns.get(i);
            // 좁은 창에서는 바뀐 내용이 먼저 줄어들지 않게 날짜를 짧게 적는다
            int width = JBUI.scale(!wide && column == Column.DATE ? 95 : column.width);
            table.getColumnModel().getColumn(i).setPreferredWidth(width);
            if (column == Column.COMMIT || !wide && column != Column.CHANGE) table.getColumnModel().getColumn(i).setMaxWidth(width * 3 / 2);
        }
        table.getSelectionModel().addListSelectionListener(event -> showDetails());
        listen();

        details.addHyperlinkListener(event -> {
            if (event.getEventType() == HyperlinkEvent.EventType.ACTIVATED) openCommit(project, event.getDescription());
        });
        JBScrollPane list = new JBScrollPane(table), page = new JBScrollPane(details);
        list.setBorder(JBUI.Borders.empty());
        page.setBorder(JBUI.Borders.empty());
        OnePixelSplitter splitter = new OnePixelSplitter(true, 0.6f);
        splitter.setFirstComponent(list);
        splitter.setSecondComponent(page);
        add(splitter, BorderLayout.CENTER);
        note.setBorder(JBUI.Borders.empty(4, 8));
        add(note, BorderLayout.SOUTH);
        if (!wide) {
            // 창이 넓으면 Git Log처럼 옆에 놓는다
            addComponentListener(new ComponentAdapter() {
                @Override
                public void componentResized(ComponentEvent event) {
                    splitter.setOrientation(getWidth() < JBUI.scale(760));
                }
            });
        }
    }

    private void listen() {
        MouseAdapter mouse = new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                int row = table.rowAtPoint(event.getPoint());
                if (event.getButton() != MouseEvent.BUTTON1 || row < 0) return;
                if (onCommit(event) || event.getClickCount() == 2) openCommit(project, shown.get(row).version().revision());
            }

            @Override
            public void mouseMoved(MouseEvent event) {
                table.setCursor(onCommit(event) ? Cursor.getPredefinedCursor(Cursor.HAND_CURSOR) : null);
            }

            private boolean onCommit(MouseEvent event) {
                int row = table.rowAtPoint(event.getPoint()), column = table.columnAtPoint(event.getPoint());
                return row >= 0 && column >= 0 && columns.get(table.convertColumnIndexToModel(column)) == Column.COMMIT
                        && !shown.get(row).version().revision().isEmpty();
            }
        };
        table.addMouseListener(mouse);
        table.addMouseMotionListener(mouse);
        table.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke("ENTER"), "open");
        table.getActionMap().put("open", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                if (table.getSelectedRow() >= 0) openCommit(project, shown.get(table.getSelectedRow()).version().revision());
            }
        });
    }

    /** 같은 변경을 다시 받으면 고른 줄을 그대로 둔다. */
    void show(List<Change> changes, String text) {
        note.setText(text);
        note.setVisible(!text.isBlank());
        if (changes.equals(shown)) return;
        shown = List.copyOf(changes);
        model.fireTableDataChanged();
        if (shown.isEmpty()) details.setText("");
        else table.setRowSelectionInterval(0, 0);
    }

    private void showDetails() {
        int row = table.getSelectedRow();
        if (row < 0 || row >= shown.size()) return;
        details.setText("<html><body>" + details(shown.get(row)) + "</body></html>");
        details.setCaretPosition(0);
    }

    static JEditorPane page() {
        JEditorPane page = new JEditorPane();
        page.setEditorKit(new HTMLEditorKitBuilder().withWordWrapViewFactory().build());
        page.setEditable(false);
        page.setOpaque(false);
        page.setBorder(JBUI.Borders.empty(8));
        return page;
    }

    static String details(Change change) {
        Term term = change.term();
        TermHistory.Version version = change.version();
        StringBuilder html = new StringBuilder("<b>").append(TermDetailPanel.escape(term.word())).append("</b> = ")
                .append(TermDetailPanel.escape(term.codeInNames())).append("<br>").append(TermDetailPanel.escape(summary(change, "\n")));
        if (change.kind() != TermHistory.Kind.EDITED && !term.description().isEmpty()) html.append("<br>").append(TermDetailPanel.escape(term.description()));
        html.append("<br><br>").append(TermDetailPanel.gray(TermDetailPanel.escape(version.date() == null ? date(change) : version.author() + " · " + date(change))));
        if (!version.revision().isEmpty()) html.append("&nbsp;&nbsp;").append(link(version));
        if (!version.message().isEmpty()) html.append("<br><br>").append(TermDetailPanel.escape(version.message()));
        return html.toString();
    }

    /** 누르면 {@link #openCommit}으로 여는 커밋 번호. 열 수 없으면 빈 문자열이다. */
    static String link(TermHistory.Version version) {
        String revision = StringUtil.escapeXmlEntities(version.revision());
        return revision.isEmpty() ? "" : "<a href=\"" + revision + "\">" + brief(version.revision()) + "</a>";
    }

    private static String brief(String revision) {
        return StringUtil.first(revision, 8, false);
    }

    static void openCommit(Project project, @Nullable String revision) {
        VersionReader reader = project.getService(VersionReader.class);
        VirtualFile file = GlossaryService.getInstance(project).findFile();
        if (reader != null && file != null && revision != null && !revision.isEmpty()) reader.open(file, revision);
    }

    static String summary(Change change, String separator) {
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

    static String date(Change change) {
        return change.version().date() == null ? Texts.get("history.uncommitted") : DateFormatUtil.formatDateTime(change.version().date());
    }

    private final class Model extends AbstractTableModel {
        @Override
        public int getRowCount() {
            return shown.size();
        }

        @Override
        public int getColumnCount() {
            return columns.size();
        }

        @Override
        public String getColumnName(int column) {
            return Texts.get(columns.get(column).title);
        }

        @Override
        public Object getValueAt(int row, int column) {
            Change change = shown.get(row);
            TermHistory.Version version = change.version();
            return switch (columns.get(column)) {
                case TERM -> change.term().word();
                case CHANGE -> GlossaryMarkdown.oneLine(summary(change, ", "));
                case MESSAGE -> version.message().lines().findFirst().orElse("");
                case AUTHOR -> version.author();
                case DATE -> version.date() == null || columns.size() == Column.values().length ? date(change) : DateFormatUtil.formatDate(version.date());
                case COMMIT -> brief(version.revision());
            };
        }
    }

    private final class Renderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focused, int row, int column) {
            super.getTableCellRendererComponent(table, value, selected, false, row, column);
            Column kind = columns.get(table.convertColumnIndexToModel(column));
            setBorder(JBUI.Borders.empty(0, 6));
            setBackground(RenderingUtil.getBackground(table, selected));
            setForeground(selected ? RenderingUtil.getForeground(table, true) : kind == Column.COMMIT ? JBUI.CurrentTheme.Link.Foreground.ENABLED
                    : kind == Column.AUTHOR || kind == Column.DATE ? UIUtil.getContextHelpForeground() : RenderingUtil.getForeground(table, false));
            setToolTipText(kind == Column.COMMIT && !getText().isEmpty() ? Texts.get("history.open")
                    : kind == Column.DATE ? date(shown.get(row)) : null);
            return this;
        }
    }
}
