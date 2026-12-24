package io.github.ubiquitous.ui;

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

/** 파일의 열을 사전의 열과 연결하고, 사전이 어떻게 바뀔지 미리 보여 준다. */
final class ImportDialog extends DialogWrapper {

    /** name이 빈 문자열이면 가져오지 않는다. */
    private record Target(String name, String label) {
        @Override
        public String toString() {
            return label;
        }
    }

    private static final Target NONE = new Target("", "가져오지 않음");

    private final List<Sheet> sheets;
    private final List<Term> terms;
    private final List<String> columns;
    private final ComboBox<String> sheet;
    private final List<ComboBox<Target>> mapping = new ArrayList<>();
    private final JPanel mappingPanel = new JPanel(new BorderLayout());
    private final JBCheckBox overwrite = new JBCheckBox("이미 있는 용어는 파일의 값으로 고치기 (빈 칸은 무시)");
    private final JBLabel summary = new JBLabel();
    private final DefaultTableModel model = new DefaultTableModel(new Object[]{"행", "결과", "한국어", "영어", "내용"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private ImportPlan plan;

    ImportDialog(Project project, List<Sheet> sheets, List<Term> terms, List<String> columns) {
        super(project);
        this.sheets = sheets;
        this.terms = terms;
        this.columns = columns;
        sheet = new ComboBox<>(sheets.stream().map(Sheet::name).toArray(String[]::new));
        for (int i = sheets.size() - 1; i >= 0; i--) if (sheets.get(i).hasGlossary()) sheet.setSelectedIndex(i);
        sheet.addActionListener(event -> showSheet());
        overwrite.addActionListener(event -> update());
        setTitle("용어 가져오기");
        setOKButtonText("가져오기");
        showSheet();
        init();
    }

    private Sheet selected() {
        return sheets.get(sheet.getSelectedIndex());
    }

    private void showSheet() {
        List<String> titles = selected().rows().get(selected().header());
        List<String> names = GlossaryMarkdown.columnNames(titles.stream().map(String::strip).toList());
        mapping.clear();
        FormBuilder form = FormBuilder.createFormBuilder();
        Set<String> used = new HashSet<>();
        for (int i = 0; i < titles.size(); i++) {
            String title = titles.get(i).replaceAll("\\s+", " ").strip();
            ComboBox<Target> targets = new ComboBox<>();
            targets.addItem(NONE);
            for (String column : columns) targets.addItem(new Target(column, column));
            if (!title.isEmpty() && !columns.contains(title)) targets.addItem(new Target(title, "새 열: " + title));
            String name = names.get(i).replaceAll("\\s+", " ");
            for (int j = 1; j < targets.getItemCount(); j++) {
                if (targets.getItemAt(j).name().equals(name) && used.add(name)) targets.setSelectedIndex(j);
            }
            targets.addActionListener(event -> update());
            mapping.add(targets);
            form.addLabeledComponent((title.isEmpty() ? "(제목 없음 " + (i + 1) + "열)" : title) + " →", targets);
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
                model.addRow(new Object[]{row.number(), row.status(), row.term().korean(), row.term().english(), row.detail()});
            }
            List<String> counts = new ArrayList<>();
            for (Status status : Status.values()) if (plan.count(status) > 0) counts.add(status + " " + plan.count(status) + "개");
            summary.setText(counts.isEmpty() ? "가져올 용어가 없습니다." : String.join(", ", counts));
        }
        setOKActionEnabled(plan != null && plan.count(Status.ADD) + plan.count(Status.CHANGE) > 0);
    }

    private String problem() {
        List<String> names = names().stream().filter(name -> !name.isEmpty()).toList();
        for (String required : List.of(GlossaryMarkdown.KOREAN, GlossaryMarkdown.ENGLISH)) {
            if (!names.contains(required)) return "'" + required + "'에 연결할 열을 고르세요.";
        }
        Set<String> seen = new HashSet<>();
        for (String name : names) if (!seen.add(name)) return "두 개 이상의 열이 '" + name + "'에 연결되어 있습니다.";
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
        if (sheets.size() > 1) form.addLabeledComponent("시트:", sheet);
        return form.addComponent(new JBLabel("파일의 열을 사전의 어느 열에 넣을지 고르세요."))
                .addComponent(mappingScroll).addComponent(overwrite).addVerticalGap(4).addComponent(summary)
                .addComponentFillVertically(tableScroll, 4).getPanel();
    }
}
