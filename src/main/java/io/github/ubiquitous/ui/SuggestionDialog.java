package io.github.ubiquitous.ui;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.ui.AnimatedIcon;
import com.intellij.ui.CollectionListModel;
import com.intellij.ui.ColoredListCellRenderer;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBList;
import com.intellij.ui.components.JBLoadingPanel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.JBUI;
import io.github.ubiquitous.ai.NamingRequest;
import io.github.ubiquitous.ai.Suggestion;
import io.github.ubiquitous.glossary.Term;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.ListSelectionModel;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 위에서는 적용할 이름을 고르고, 아래에서는 사전에 추가할 용어를 고르고 다듬는다. */
public final class SuggestionDialog extends DialogWrapper {

    private final CollectionListModel<Suggestion.Name> nameModel;
    private final JBList<Suggestion.Name> names;
    private final JBLabel termMessage = new JBLabel();
    private final JBCheckBox applyName = new JBCheckBox("선택한 이름 적용", true);
    private final DefaultTableModel terms;
    private final JBTable termTable;
    private final Set<String> known = new HashSet<>();
    private final JBLoadingPanel namesPanel = new JBLoadingPanel(new BorderLayout(), getDisposable());
    private final Set<String> proposed = new HashSet<>();

    /** 이름을 기다리는 상태로 만든다. 도착하면 {@link #showNames}로 채운다. */
    public SuggestionDialog(Project project, NamingRequest request, String provider) {
        super(project);

        nameModel = new CollectionListModel<>();
        names = new JBList<>(nameModel);
        names.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        names.setCellRenderer(new NameRenderer());
        names.getEmptyText().setText("");
        applyName.setEnabled(false);
        namesPanel.add(new JBScrollPane(names), BorderLayout.CENTER);
        namesPanel.setLoadingText(provider + "가 이름을 추천하는 중…");
        namesPanel.startLoading();

        terms = new DefaultTableModel(new Object[]{"추가", "한국어", "영어", "설명", "제안 이유"}, 0) {
            @Override
            public Class<?> getColumnClass(int column) {
                return column == 0 ? Boolean.class : String.class;
            }

            @Override
            public boolean isCellEditable(int row, int column) {
                return column < 4;
            }
        };
        termTable = new JBTable(terms);
        termTable.setVisibleRowCount(3);
        termTable.getEmptyText().setText("");
        int[] widths = {40, 100, 130, 280, 230};
        for (int i = 0; i < widths.length; i++) {
            termTable.getColumnModel().getColumn(i).setPreferredWidth(JBUI.scale(widths[i]));
        }

        termMessage.setText("이름을 추천받은 뒤 추가할 용어를 확인합니다.");
        setTitle(request.currentName().isEmpty() ? "이름 추천" : "이름 추천: " + request.currentName());
        setOKButtonText("적용");
        init();
        setOKActionEnabled(false);
    }

    public void showNames(Suggestion suggestion, List<Term> glossary, boolean loadingDetails) {
        glossary.forEach(term -> known.add(term.korean()));
        namesPanel.stopLoading();
        nameModel.add(suggestion.names());
        names.setSelectedIndex(0);
        applyName.setEnabled(!suggestion.names().isEmpty());
        applyName.setSelected(!suggestion.names().isEmpty());
        setOKActionEnabled(true);
        if (loadingDetails) {
            termMessage.setIcon(new AnimatedIcon.Default());
            termMessage.setText("추천 이유와 추가할 용어를 확인하는 중입니다. 기다리지 않고 바로 적용해도 됩니다.");
        } else {
            showTerms(suggestion.newTerms());
        }
    }

    @Override
    protected JComponent createCenterPanel() {
        JPanel panel = new JPanel(new BorderLayout(0, JBUI.scale(12)));
        JPanel top = new JPanel(new BorderLayout(0, JBUI.scale(4)));
        top.add(applyName, BorderLayout.NORTH);
        top.add(namesPanel, BorderLayout.CENTER);
        panel.add(top, BorderLayout.CENTER);
        JPanel bottom = new JPanel(new BorderLayout(0, JBUI.scale(4)));
        bottom.add(termMessage, BorderLayout.NORTH);
        bottom.add(new JBScrollPane(termTable), BorderLayout.CENTER);
        panel.add(bottom, BorderLayout.SOUTH);
        panel.setPreferredSize(JBUI.size(800, 340));
        return panel;
    }

    /** 나중에 도착한 이유와 용어 제안을 채운다. 이름의 순서와 사용자가 고른 항목은 그대로 둔다. */
    public void showDetails(Suggestion details) {
        Map<String, Suggestion.Name> byName = details.names().stream()
                .collect(Collectors.toMap(Suggestion.Name::name, Function.identity(), (first, second) -> first));
        proposed.clear();
        showTerms(details.newTerms());
        for (int i = 0; i < nameModel.getSize(); i++) {
            Suggestion.Name detailed = byName.get(nameModel.getElementAt(i).name());
            if (detailed != null) nameModel.setElementAt(detailed, i);
        }
    }

    public void showDetailsError(String message) {
        termMessage.setIcon(null);
        termMessage.setText("추천 이유와 추가할 용어를 가져오지 못했습니다. 이름은 적용할 수 있습니다.");
        termMessage.setToolTipText(message);
    }

    private void showTerms(List<Suggestion.NewTerm> newTerms) {
        for (Suggestion.NewTerm term : newTerms) {
            proposed.add(term.korean());
            // 사전은 팀의 합의이므로 기본값은 추가하지 않음이다
            terms.addRow(new Object[]{false, term.korean(), term.english(), term.description(), term.reason()});
        }
        termMessage.setIcon(null);
        termMessage.setText(newTerms.isEmpty() ? "용어 사전에 추가할 개념이 없습니다."
                : "용어 사전에 없는 개념입니다. 추가할 용어를 선택하세요. 셀을 눌러 고칠 수 있습니다.");
    }

    @Override
    public JComponent getPreferredFocusedComponent() {
        return names;
    }

    @Override
    public void doCancelAction() {
        super.doCancelAction();
    }

    @Override
    protected void doOKAction() {
        if (termTable.isEditing()) termTable.getCellEditor().stopCellEditing();
        super.doOKAction();
    }

    @Override
    protected @Nullable ValidationInfo doValidate() {
        for (Term term : selectedTerms()) {
            if (term.korean().isBlank() || term.english().isBlank()) {
                return new ValidationInfo("추가할 용어에는 한국어와 영어가 모두 필요합니다.", termTable);
            }
        }
        return null;
    }

    /** 이름을 적용하지 않기로 했으면 null이다. */
    public @Nullable String selectedName() {
        Suggestion.Name name = names.getSelectedValue();
        return applyName.isSelected() && name != null ? name.name() : null;
    }

    public List<Term> selectedTerms() {
        List<Term> result = new ArrayList<>();
        for (int row = 0; row < terms.getRowCount(); row++) {
            if (!Boolean.TRUE.equals(terms.getValueAt(row, 0))) continue;
            result.add(new Term(text(row, 1), text(row, 2), text(row, 3)));
        }
        return result;
    }

    private String text(int row, int column) {
        Object value = terms.getValueAt(row, column);
        return value == null ? "" : value.toString().strip();
    }

    private final class NameRenderer extends ColoredListCellRenderer<Suggestion.Name> {
        @Override
        protected void customizeCellRenderer(@NotNull JList<? extends Suggestion.Name> list, Suggestion.Name value,
                                             int index, boolean selected, boolean hasFocus) {
            append(value.name(), SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES);
            // AI의 주장을 그대로 믿지 않고 실제 사전과 대조해 표시한다
            List<String> inGlossary = value.terms().stream().filter(known::contains).toList();
            List<String> isNew = value.terms().stream().filter(proposed::contains).toList();
            if (!inGlossary.isEmpty()) append("  사전: " + String.join(", ", inGlossary));
            if (!isNew.isEmpty()) {
                append("  신규: " + String.join(", ", isNew), SimpleTextAttributes.ERROR_ATTRIBUTES);
            }
            append("  " + value.reason(), SimpleTextAttributes.GRAYED_ATTRIBUTES);
            setToolTipText(value.reason());
        }
    }
}
