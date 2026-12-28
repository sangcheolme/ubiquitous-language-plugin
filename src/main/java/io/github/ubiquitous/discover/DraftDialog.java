package io.github.ubiquitous.discover;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.JBUI;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** Lets the user edit the AI's drafts and choose the terms to add to the glossary. */
final class DraftDialog extends DialogWrapper {

    private final Project project;
    private final List<Draft> drafts;
    private final DefaultTableModel model;
    private final boolean typed;
    private final JBTable table;

    DraftDialog(Project project, List<Draft> drafts) {
        super(project);
        this.project = project;
        this.drafts = drafts;
        GlossaryService glossary = GlossaryService.getInstance(project);
        // Adding a term should not create a type column in a glossary that has none
        typed = glossary.newTermColumns().contains(GlossaryMarkdown.TYPE);
        List<String> header = new ArrayList<>(List.of(Texts.get("status.add"), glossary.title(GlossaryMarkdown.TERM),
                glossary.title(GlossaryMarkdown.CODE), glossary.title(GlossaryMarkdown.DESCRIPTION)));
        if (typed) header.add(glossary.title(GlossaryMarkdown.TYPE));
        header.add(Texts.get("discover.from"));
        model = new DefaultTableModel(header.toArray(), 0) {
            @Override
            public Class<?> getColumnClass(int column) {
                return column == 0 ? Boolean.class : String.class;
            }

            @Override
            public boolean isCellEditable(int row, int column) {
                return column < (typed ? 5 : 4);
            }
        };
        for (Draft draft : drafts) {
            Term term = draft.term();
            // A glossary is a team agreement, so nothing is selected by default
            String from = draft.from().stream().flatMap(candidate -> candidate.names().stream()).distinct().limit(4)
                    .collect(Collectors.joining(", "));
            model.addRow(typed ? new Object[]{false, term.word(), term.code(), term.description(), term.get(GlossaryMarkdown.TYPE), from}
                    : new Object[]{false, term.word(), term.code(), term.description(), from});
        }
        table = new JBTable(model) {
            @Override
            public String getToolTipText(@NotNull MouseEvent event) {
                int row = rowAtPoint(event.getPoint()), column = columnAtPoint(event.getPoint());
                if (row < 0 || column < 1) return null;
                return column < (typed ? 5 : 4) ? String.valueOf(getValueAt(row, column))
                        : drafts.get(row).from().stream().map(Vocabulary.Candidate::path).distinct().collect(Collectors.joining(", "));
            }
        };
        setTitle(Texts.get("discover.title"));
        setOKButtonText(Texts.get("discover.add"));
        setCancelButtonText(Texts.get("button.cancel"));
        init();
    }

    @Override
    protected @NotNull JComponent createCenterPanel() {
        int[] widths = typed ? new int[]{40, 110, 130, 370, 70, 240} : new int[]{40, 110, 130, 400, 260};
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(JBUI.scale(widths[i]));
        table.putClientProperty("terminateEditOnFocusLost", true);
        JBCheckBox all = new JBCheckBox(Texts.get("discover.all", drafts.size()));
        all.addActionListener(event -> {
            for (int row = 0; row < model.getRowCount(); row++) model.setValueAt(all.isSelected(), row, 0);
        });
        JPanel top = new JPanel(new BorderLayout(0, JBUI.scale(6)));
        top.add(new JBLabel("<html>" + Texts.get("discover.review") + "</html>"), BorderLayout.NORTH);
        top.add(all, BorderLayout.CENTER);
        JPanel panel = new JPanel(new BorderLayout(0, JBUI.scale(8)));
        panel.add(top, BorderLayout.NORTH);
        panel.add(new JBScrollPane(table), BorderLayout.CENTER);
        panel.setPreferredSize(JBUI.size(960, 480));
        return panel;
    }

    @Override
    protected @Nullable ValidationInfo doValidate() {
        List<Term> selected = selected();
        if (selected.isEmpty()) return new ValidationInfo(Texts.get("discover.select"), table);
        for (Term term : selected) {
            if (term.word().isEmpty() || term.code().isEmpty()) {
                return new ValidationInfo(Texts.get("dialog.incomplete", model.getColumnName(1), model.getColumnName(2)), table);
            }
        }
        return null;
    }

    @Override
    protected void doOKAction() {
        if (table.isEditing()) table.getCellEditor().stopCellEditing();
        if (doValidate() != null) return;
        try {
            TermDiscovery.save(project, selected());
        } catch (IOException e) {
            setErrorText(e.getMessage(), table);
            return;
        }
        super.doOKAction();
    }

    List<Term> selected() {
        List<Term> terms = new ArrayList<>();
        for (int row = 0; row < model.getRowCount(); row++) {
            if (Boolean.TRUE.equals(model.getValueAt(row, 0)))
                terms.add(Term.of(typed ? text(row, 4) : "", text(row, 1), text(row, 2), text(row, 3)));
        }
        return terms;
    }

    private String text(int row, int column) {
        Object value = model.getValueAt(row, column);
        return value == null ? "" : value.toString().strip();
    }
}
