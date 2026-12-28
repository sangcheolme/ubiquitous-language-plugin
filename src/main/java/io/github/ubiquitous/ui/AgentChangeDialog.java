package io.github.ubiquitous.ui;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.ui.AppIcon;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.JBUI;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.exchange.ImportPlan.Row;
import io.github.ubiquitous.exchange.ImportPlan.Status;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.source.SourceLink;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;

/** Shows how a coding agent wants to change the glossary and lets the user choose the rows to save. */
public final class AgentChangeDialog extends DialogWrapper {

    private final List<Row> rows;
    private final DefaultTableModel model;
    private final String target;

    AgentChangeDialog(Project project, List<Row> rows) {
        super(project);
        this.rows = rows;
        GlossaryService glossary = GlossaryService.getInstance(project);
        SourceLink link = glossary.link();
        target = link == null ? glossary.path() : GlossaryPanel.sourceName(link);
        model = new DefaultTableModel(new Object[]{Texts.get("agent.save"), Texts.get("import.result"),
                glossary.title(GlossaryMarkdown.TERM),
                glossary.title(GlossaryMarkdown.CODE), Texts.get("import.detail")}, 0) {
            @Override
            public Class<?> getColumnClass(int column) {
                return column == 0 ? Boolean.class : String.class;
            }

            @Override
            public boolean isCellEditable(int row, int column) {
                return column == 0;
            }
        };
        for (Row row : rows) {
            Term term = row.term();
            model.addRow(new Object[]{true, row.status().toString(), term.word(), term.code(),
                    row.status() == Status.CHANGE ? ImportDialog.detail(row, glossary::title) : added(term)});
        }
        model.addTableModelListener(event -> setOKActionEnabled(!selected().isEmpty()));
        setTitle(Texts.get("agent.title"));
        setOKButtonText(Texts.get("agent.save"));
        setCancelButtonText(Texts.get("button.cancel"));
        init();
    }

    /**
     * Returns the approved rows, or an empty list when cancelled. The user may be looking at a terminal, so the IDE
     * icon also asks for attention.
     */
    public static List<Row> ask(Project project, List<Row> rows) {
        AgentChangeDialog dialog = new AgentChangeDialog(project, rows);
        AppIcon.getInstance().requestAttention(project, true);
        return dialog.showAndGet() ? dialog.selected() : List.of();
    }

    private static String added(Term term) {
        List<String> parts = new ArrayList<>();
        for (String column : List.of(GlossaryMarkdown.TYPE, GlossaryMarkdown.ABBREVIATION, GlossaryMarkdown.DESCRIPTION)) {
            if (!term.get(column).isEmpty()) parts.add(GlossaryMarkdown.oneLine(term.get(column)));
        }
        return String.join(" · ", parts);
    }

    List<Row> selected() {
        List<Row> selected = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) if (Boolean.TRUE.equals(model.getValueAt(i, 0))) selected.add(rows.get(i));
        return selected;
    }

    @Override
    protected @NotNull JComponent createCenterPanel() {
        JBTable table = new JBTable(model) {
            @Override
            public String getToolTipText(@NotNull MouseEvent event) {
                int row = rowAtPoint(event.getPoint()), column = columnAtPoint(event.getPoint());
                return row < 0 || column < 1 ? null : String.valueOf(getValueAt(row, column));
            }
        };
        int[] widths = {45, 55, 120, 140, 400};
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(JBUI.scale(widths[i]));
        JPanel panel = new JPanel(new BorderLayout(0, JBUI.scale(8)));
        panel.add(new JBLabel(Texts.get("agent.message", target)), BorderLayout.NORTH);
        panel.add(new JBScrollPane(table), BorderLayout.CENTER);
        panel.setPreferredSize(JBUI.size(760, 220));
        return panel;
    }
}
