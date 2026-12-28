package io.github.ubiquitous.ui;

import io.github.ubiquitous.Texts;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBUI;
import io.github.ubiquitous.exchange.ImportPlan;
import io.github.ubiquitous.exchange.ImportPlan.Status;
import io.github.ubiquitous.exchange.Sheet;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.Term;

import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;

/** Maps the columns of a file to glossary columns and previews how the glossary will change. */
final class ImportDialog extends DialogWrapper {

    /** An empty {@code name} means the column is not imported. */
    private record Target(String name, String label) {
        @Override
        public String toString() {
            return label;
        }
    }

    private final List<Sheet> sheets;
    private final List<Term> terms;
    private final List<String> columns;
    private final ComboBox<String> sheet;
    private final List<ComboBox<Target>> mapping = new ArrayList<>();
    private final JPanel mappingPanel = new JPanel(new BorderLayout());
    private final JBCheckBox overwrite = new JBCheckBox(Texts.get("import.overwrite"));
    private final JBLabel summary = new JBLabel();
    private final DefaultTableModel model = new DefaultTableModel() {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final UnaryOperator<String> titles;
    private ImportPlan plan;

    ImportDialog(Project project, List<Sheet> sheets, List<Term> terms, List<String> columns, UnaryOperator<String> titles) {
        super(project);
        this.sheets = sheets;
        this.terms = terms;
        this.columns = columns;
        this.titles = titles;
        model.setColumnIdentifiers(new Object[]{Texts.get("import.row"), Texts.get("import.result"),
                titles.apply(GlossaryMarkdown.TERM), titles.apply(GlossaryMarkdown.CODE), Texts.get("import.detail")});
        sheet = new ComboBox<>(sheets.stream().map(Sheet::name).toArray(String[]::new));
        for (int i = sheets.size() - 1; i >= 0; i--) if (sheets.get(i).hasGlossary()) sheet.setSelectedIndex(i);
        sheet.addActionListener(event -> showSheet());
        overwrite.addActionListener(event -> update());
        setTitle(Texts.get("command.import"));
        setOKButtonText(Texts.get("import.ok"));
        showSheet();
        setCancelButtonText(Texts.get("button.cancel"));
        init();
    }

    private Sheet selected() {
        return sheets.get(sheet.getSelectedIndex());
    }

    private void showSheet() {
        List<String> headers = selected().rows().get(selected().header());
        List<String> names = GlossaryMarkdown.columnNames(headers.stream().map(String::strip).toList());
        mapping.clear();
        FormBuilder form = FormBuilder.createFormBuilder();
        Set<String> used = new HashSet<>();
        for (int i = 0; i < headers.size(); i++) {
            String title = headers.get(i).replaceAll("\\s+", " ").strip(), name = names.get(i).replaceAll("\\s+", " ");
            ComboBox<Target> targets = new ComboBox<>();
            targets.addItem(new Target("", Texts.get("import.none")));
            for (String column : columns) targets.addItem(new Target(column, titles.apply(column)));
            if (!title.isEmpty() && !columns.contains(title)
                    && columns.stream().noneMatch(column -> titles.apply(column)
                            .equals(title))) targets.addItem(new Target(columns.contains(name) ? title : name,
                    Texts.get("import.new.column", title)));
            for (int j = 1; j < targets.getItemCount(); j++) {
                if (targets.getItemAt(j).name().equals(name) && used.add(name)) targets.setSelectedIndex(j);
            }
            targets.addActionListener(event -> update());
            mapping.add(targets);
            form.addLabeledComponent((title.isEmpty() ? Texts.get("import.untitled", i + 1) : title) + " →", targets);
        }
        mappingPanel.removeAll();
        mappingPanel.add(form.getPanel(), BorderLayout.NORTH);
        mappingPanel.revalidate();
        mappingPanel.repaint();
        update();
    }

    private List<String> names() {
        return mapping.stream().map(box -> ((Target) box.getSelectedItem()).name()).toList();
    }

    private void update() {
        model.setRowCount(0);
        plan = null;
        String problem = problem();
        if (problem != null) {
            summary.setText(problem);
        } else {
            plan = ImportPlan.of(terms, selected(), names(), overwrite.isSelected());
            for (ImportPlan.Row row : plan.rows()) {
                model.addRow(new Object[]{row.number(), row.status(), row.term().word(), row.term().code(), detail(row, titles)});
            }
            List<String> counts = new ArrayList<>();
            for (Status status : Status.values()) if (plan.count(status) > 0)
                counts.add(Texts.get("import.count", status, plan.count(status)));
            summary.setText(counts.isEmpty() ? Texts.get("import.empty") : String.join(", ", counts));
        }
        setOKActionEnabled(plan != null && plan.count(Status.ADD) + plan.count(Status.CHANGE) > 0);
    }

    static String detail(ImportPlan.Row row, UnaryOperator<String> titles) {
        if (row.changes().isEmpty()) return row.reason();
        List<String> details = new ArrayList<>();
        row.changes().forEach((column, value) -> {
            String before = row.existing().get(column);
            details.add(titles.apply(column) + ": " + (before.isEmpty() ? Texts.get("import.blank") : GlossaryMarkdown.oneLine(before))
                    + " → " + GlossaryMarkdown.oneLine(value));
        });
        return String.join(", ", details);
    }

    private String problem() {
        List<String> names = names().stream().filter(name -> !name.isEmpty()).toList();
        // Code names can be made from English terms, so without that column each row is judged on its own
        if (!names.contains(GlossaryMarkdown.TERM)) return Texts.get("import.choose", titles.apply(GlossaryMarkdown.TERM));
        Set<String> seen = new HashSet<>();
        for (String name : names) if (!seen.add(name)) return Texts.get("import.twice", titles.apply(name));
        return null;
    }

    ImportPlan plan() {
        return plan;
    }

    @Override
    protected ValidationInfo doValidate() {
        String problem = problem();
        return problem == null ? null : new ValidationInfo(problem);
    }

    @Override
    protected JComponent createCenterPanel() {
        JBTable table = new JBTable(model);
        int[] widths = {40, 60, 120, 140, 420};
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(JBUI.scale(widths[i]));
        JBScrollPane mappingScroll = new JBScrollPane(mappingPanel);
        mappingScroll.setBorder(JBUI.Borders.empty());
        mappingScroll.setPreferredSize(new Dimension(JBUI.scale(780), Math.min(JBUI.scale(220),
                mappingPanel.getPreferredSize().height + JBUI.scale(8))));
        JBScrollPane tableScroll = new JBScrollPane(table);
        tableScroll.setPreferredSize(JBUI.size(780, 260));
        FormBuilder form = FormBuilder.createFormBuilder();
        if (sheets.size() > 1) form.addLabeledComponent(Texts.get("import.sheet"), sheet);
        return form.addComponent(new JBLabel(Texts.get("import.message")))
                .addComponent(mappingScroll).addComponent(overwrite).addVerticalGap(4).addComponent(summary)
                .addComponentFillVertically(tableScroll, 4).getPanel();
    }
}
