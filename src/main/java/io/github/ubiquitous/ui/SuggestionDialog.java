package io.github.ubiquitous.ui;

import io.github.ubiquitous.Texts;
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
import io.github.ubiquitous.ai.TokenUsage;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.GlossaryService;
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

    private final GlossaryService glossary;
    private final CollectionListModel<Suggestion.Name> nameModel;
    private final JBList<Suggestion.Name> names;
    private final JBLabel termMessage = new JBLabel(), usage = new JBLabel(" ");
    private final JBCheckBox applyName = new JBCheckBox(Texts.get("dialog.apply.name"), true);
    private final DefaultTableModel terms;
    private final boolean typed;
    private final JBTable termTable;
    private final Set<String> known = new HashSet<>();
    private final JBLoadingPanel namesPanel = new JBLoadingPanel(new BorderLayout(), getDisposable());
    private final Set<String> proposed = new HashSet<>();

    /** 이름을 기다리는 상태로 만든다. 도착하면 {@link #showNames}로 채운다. */
    public SuggestionDialog(Project project, NamingRequest request, String provider) {
        super(project);
        glossary = GlossaryService.getInstance(project);

        nameModel = new CollectionListModel<>();
        names = new JBList<>(nameModel);
        names.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        names.setCellRenderer(new NameRenderer());
        names.getEmptyText().setText("");
        applyName.setEnabled(false);
        namesPanel.add(new JBScrollPane(names), BorderLayout.CENTER);
        namesPanel.setLoadingText(Texts.get("rename.loading", provider));
        namesPanel.startLoading();

        // 분류 열이 없는 사전에 용어를 더하면서 열까지 만들지는 않는다
        typed = glossary.newTermColumns().contains(GlossaryMarkdown.TYPE);
        List<String> header = new ArrayList<>(List.of(Texts.get("status.add"), title(GlossaryMarkdown.TERM), title(GlossaryMarkdown.CODE), title(GlossaryMarkdown.DESCRIPTION)));
        if (typed) header.add(title(GlossaryMarkdown.TYPE));
        header.add(Texts.get("dialog.column.reason"));
        terms = new DefaultTableModel(header.toArray(), 0) {
            @Override
            public Class<?> getColumnClass(int column) {
                return column == 0 ? Boolean.class : String.class;
            }

            @Override
            public boolean isCellEditable(int row, int column) {
                return column < (typed ? 5 : 4);
            }
        };
        termTable = new JBTable(terms);
        termTable.setVisibleRowCount(3);
        termTable.getEmptyText().setText("");
        int[] widths = typed ? new int[]{40, 100, 130, 260, 70, 200} : new int[]{40, 100, 130, 280, 230};
        for (int i = 0; i < widths.length; i++) {
            termTable.getColumnModel().getColumn(i).setPreferredWidth(JBUI.scale(widths[i]));
        }

        termMessage.setText(Texts.get("dialog.wait"));
        setTitle(Texts.get("dialog.title") + (request.currentName().isEmpty() ? "" : ": " + request.currentName()));
        setOKButtonText(Texts.get("dialog.apply"));
        init();
        setOKActionEnabled(false);
    }

    private String title(String column) {
        return glossary.title(column);
    }

    public void showNames(Suggestion suggestion, List<Term> glossaryTerms, boolean loadingDetails) {
        glossaryTerms.forEach(term -> known.add(term.word()));
        namesPanel.stopLoading();
        nameModel.add(suggestion.names());
        names.setSelectedIndex(0);
        applyName.setEnabled(!suggestion.names().isEmpty());
        applyName.setSelected(!suggestion.names().isEmpty());
        setOKActionEnabled(true);
        if (loadingDetails) {
            termMessage.setIcon(new AnimatedIcon.Default());
            termMessage.setText(Texts.get("dialog.details"));
        } else {
            showTerms(suggestion.newTerms());
        }
    }

    /** 이번 추천에 쓴 토큰. 이유까지 받으면 합친 값으로 바꾼다. */
    public void showUsage(TokenUsage total) {
        usage.setText(Texts.get("tokens.this", total.text()));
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
        usage.setForeground(JBUI.CurrentTheme.ContextHelp.FOREGROUND);
        usage.setToolTipText(Texts.get("tokens.hint"));
        bottom.add(usage, BorderLayout.SOUTH);
        panel.add(bottom, BorderLayout.SOUTH);
        panel.setPreferredSize(JBUI.size(800, 360));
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
        termMessage.setText(Texts.get("dialog.details.failed"));
        termMessage.setToolTipText(message);
    }

    private void showTerms(List<Suggestion.NewTerm> newTerms) {
        for (Suggestion.NewTerm term : newTerms) {
            proposed.add(term.word());
            // 사전은 팀의 합의이므로 기본값은 추가하지 않음이다
            terms.addRow(typed ? new Object[]{false, term.word(), term.code(), term.description(), term.type(), term.reason()}
                    : new Object[]{false, term.word(), term.code(), term.description(), term.reason()});
        }
        termMessage.setIcon(null);
        termMessage.setText(newTerms.isEmpty() ? Texts.get("dialog.no.terms")
                : Texts.get("dialog.new.terms"));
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
            if (term.word().isBlank() || term.code().isBlank()) {
                return new ValidationInfo(Texts.get("dialog.incomplete", title(GlossaryMarkdown.TERM), title(GlossaryMarkdown.CODE)), termTable);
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
            result.add(Term.of(typed ? text(row, 4) : "", text(row, 1), text(row, 2), text(row, 3)));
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
            if (!inGlossary.isEmpty()) append("  " + Texts.get("dialog.known", String.join(", ", inGlossary)));
            if (!isNew.isEmpty()) {
                append("  " + Texts.get("dialog.new", String.join(", ", isNew)), SimpleTextAttributes.ERROR_ATTRIBUTES);
            }
            append("  " + value.reason(), SimpleTextAttributes.GRAYED_ATTRIBUTES);
            setToolTipText(value.reason());
        }
    }
}
