package io.github.ubiquitous.ui;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.ui.AnimatedIcon;
import com.intellij.ui.ColoredTableCellRenderer;
import com.intellij.ui.JBColor;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBLoadingPanel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.render.RenderingUtil;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.NamedColorUtil;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.ai.NamingRequest;
import io.github.ubiquitous.ai.Suggestion;
import io.github.ubiquitous.ai.TokenUsage;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.NameTerms;
import io.github.ubiquitous.glossary.Term;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.AbstractAction;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableCellRenderer;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.FontMetrics;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The upper part is for choosing a name, the lower one for adding terms missing from the glossary. A name concerns only
 * this code while a term is a team agreement, so they are decided separately. A term is saved at once with the button
 * in its row, and the dialog stays open.
 */
public final class SuggestionDialog extends DialogWrapper {

    private static final SimpleTextAttributes NEW =
            new SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, new JBColor(0x2E7D3E, 0x6AAB73));

    /** One suggested term. Values edited by the user are looked up by column. */
    private static final class Row {
        final Suggestion.NewTerm proposal;
        final Map<String, String> values = new HashMap<>();
        boolean added;

        Row(Suggestion.NewTerm proposal) {
            this.proposal = proposal;
            values.put(GlossaryMarkdown.TERM, proposal.word());
            values.put(GlossaryMarkdown.CODE, proposal.code());
            values.put(GlossaryMarkdown.DESCRIPTION, proposal.description());
            values.put(GlossaryMarkdown.TYPE, proposal.type());
        }
    }

    private final GlossaryService glossary;
    private final List<Suggestion.Name> names = new ArrayList<>();
    private final List<Row> rows = new ArrayList<>();
    /** Glossary terms by word, code name and abbreviation in lowercase, because the AI may answer with any of them. */
    private final Map<String, String> known = new HashMap<>();
    /** The columns of the lower table. The last one is the add button. */
    private final List<String> columns;
    private final NameModel nameModel = new NameModel();
    private final TermModel termModel = new TermModel();
    private final JBTable nameTable = new JBTable(nameModel), termTable = new JBTable(termModel);
    private final JBLabel termMessage = new JBLabel(), usage = new JBLabel(" "), mismatch = new JBLabel();
    private final ActionLink align = new ActionLink("", (ActionListener) event -> align());
    private final JBLoadingPanel namesPanel = new JBLoadingPanel(new BorderLayout(), getDisposable());

    /** Starts out waiting for names, which are filled in with {@link #showNames}. */
    public SuggestionDialog(Project project, NamingRequest request, String provider) {
        super(project);
        glossary = GlossaryService.getInstance(project);
        // Adding a term should not create a type column in a glossary that has none
        columns = glossary.newTermColumns().contains(GlossaryMarkdown.TYPE)
                ? List.of(GlossaryMarkdown.TERM, GlossaryMarkdown.CODE, GlossaryMarkdown.TYPE, GlossaryMarkdown.DESCRIPTION)
                : List.of(GlossaryMarkdown.TERM, GlossaryMarkdown.CODE, GlossaryMarkdown.DESCRIPTION);
        nameModel.fireTableStructureChanged();
        termModel.fireTableStructureChanged();
        setUpNames(provider);
        setUpTerms();

        termMessage.setText(Texts.get("dialog.wait"));
        setTitle(Texts.get("dialog.title") + (request.currentName().isEmpty() ? "" : ": " + request.currentName()));
        setOKButtonText(Texts.get(request.currentName().isEmpty() ? "dialog.insert" : "dialog.rename"));
        setCancelButtonText(Texts.get("button.cancel"));
        init();
        setOKActionEnabled(false);
    }

    private void setUpNames(String provider) {
        nameTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        nameTable.setVisibleRowCount(5);
        nameTable.setRowHeight(JBUI.scale(26));
        nameTable.setShowGrid(false);
        nameTable.setExpandableItemsEnabled(false);
        nameTable.getEmptyText().setText("");
        nameTable.setDefaultRenderer(Object.class, new NameRenderer());
        nameTable.getSelectionModel().addListSelectionListener(event -> {
            showMismatch();
            termTable.repaint();
        });
        // In a table Enter moves to the next row, but here it applies the selected name
        nameTable.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke("ENTER"), "apply");
        nameTable.getActionMap().put("apply", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                if (isOKActionEnabled()) doOKAction();
            }
        });
        // Tab moves to the lower table instead of the next cell
        nameTable.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke("TAB"), "leave");
        nameTable.getActionMap().put("leave", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent event) {
                nameTable.transferFocus();
            }
        });
        // Cut long reasons to the cell with …, and show the whole text on hover
        nameTable.getColumnModel().getColumn(2).setCellRenderer(new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focused, int row,
                    int column) {
                super.getTableCellRendererComponent(table, value, selected, false, row, column);
                // Match the unfocused selection color of the other cells
                setBackground(RenderingUtil.getBackground(table, selected));
                setForeground(RenderingUtil.getForeground(table, selected));
                setBorder(JBUI.Borders.empty(0, 6));
                setToolTipText(getText().isEmpty() ? null : getText());
                return this;
            }
        });
        widths(nameTable, 240, 150, 410);
        namesPanel.add(new JBScrollPane(nameTable), BorderLayout.CENTER);
        namesPanel.setLoadingText(Texts.get("rename.loading", provider));
        namesPanel.startLoading();
    }

    private void setUpTerms() {
        int button = columns.size();
        AddButton renderer = new AddButton();
        termTable.setVisibleRowCount(2);
        termTable.setRowHeight(Math.max(JBUI.scale(28), renderer.getPreferredSize().height));
        termTable.setExpandableItemsEnabled(false);
        termTable.getEmptyText().setText("");
        termTable.setDefaultRenderer(Object.class, new TermRenderer());
        // Keep the edited value when a button is clicked while a cell is being edited
        termTable.putClientProperty("terminateEditOnFocusLost", true);
        if (button == 4) widths(termTable, 120, 160, 70, 330, 120);
        else widths(termTable, 120, 160, 400, 120);
        var column = termTable.getColumnModel().getColumn(button);
        column.setCellRenderer(renderer);
        column.setMinWidth(renderer.getPreferredSize().width);
        termTable.addMouseListener(new MouseAdapter() {
            private Row pressed;

            @Override
            public void mousePressed(MouseEvent event) {
                pressed = at(event);
            }

            @Override
            public void mouseReleased(MouseEvent event) {
                if (pressed != null && pressed == at(event)) addLater(pressed);
                pressed = null;
            }

            private @Nullable Row at(MouseEvent event) {
                int row = termTable.rowAtPoint(event.getPoint());
                return event.getButton() == MouseEvent.BUTTON1 && row >= 0
                        && termTable.columnAtPoint(event.getPoint()) == button ? rows.get(row) : null;
            }
        });
        for (String key : List.of("ENTER", "SPACE")) termTable.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(key), "add");
        termTable.getActionMap().put("add", new AbstractAction() {
            /** In other cells the table does what it normally does. */
            @Override
            public boolean isEnabled() {
                return termTable.getSelectedRow() >= 0 && termTable.getColumnModel().getSelectionModel().getLeadSelectionIndex() == button;
            }

            @Override
            public void actionPerformed(ActionEvent event) {
                addLater(rows.get(termTable.getSelectedRow()));
            }
        });
    }

    private static void widths(JTable table, int... widths) {
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(JBUI.scale(widths[i]));
    }

    @Override
    protected JComponent createCenterPanel() {
        JPanel bottom = new JPanel(new BorderLayout(0, JBUI.scale(6)));
        bottom.add(termMessage, BorderLayout.NORTH);
        bottom.add(new JBScrollPane(termTable), BorderLayout.CENTER);
        JPanel warning = new JPanel(new FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0));
        mismatch.setText(" ");
        align.setVisible(false);
        warning.add(mismatch);
        warning.add(align);
        bottom.add(warning, BorderLayout.SOUTH);

        JPanel panel = new JPanel(new BorderLayout(0, JBUI.scale(12)));
        panel.add(namesPanel, BorderLayout.CENTER);
        panel.add(bottom, BorderLayout.SOUTH);
        // A table does not report its required height before it is shown
        panel.setPreferredSize(JBUI.size(800, 340));
        return panel;
    }

    /** Shows the token count in small text on the same line as the buttons. */
    @Override
    protected JPanel createSouthAdditionalPanel() {
        usage.setFont(JBUI.Fonts.smallFont());
        usage.setForeground(JBUI.CurrentTheme.ContextHelp.FOREGROUND);
        JPanel panel = new JPanel(new BorderLayout());
        panel.add(usage, BorderLayout.CENTER);
        return panel;
    }

    public void showNames(Suggestion suggestion, List<Term> glossaryTerms, boolean loadingDetails) {
        glossaryTerms.forEach(term -> known.put(key(term.word()), term.word()));
        // A word written the same as another term's code name means the word
        glossaryTerms.forEach(term -> {
            known.putIfAbsent(key(term.code()), term.word());
            if (!term.abbreviation().isEmpty()) known.putIfAbsent(key(term.abbreviation()), term.word());
        });
        namesPanel.stopLoading();
        names.addAll(suggestion.names());
        nameModel.fireTableDataChanged();
        if (!names.isEmpty()) nameTable.setRowSelectionInterval(0, 0);
        setOKActionEnabled(!names.isEmpty());
        if (loadingDetails) {
            message(new AnimatedIcon.Default(), Texts.get("dialog.details"), null);
        } else {
            showTerms(suggestion.newTerms());
        }
    }

    /**
     * Fills in the reasons and term suggestions that arrive later. The order of names and the user's selection stay.
     */
    public void showDetails(Suggestion details) {
        Map<String, Suggestion.Name> byName = details.names().stream()
                .collect(Collectors.toMap(Suggestion.Name::name, Function.identity(), (first, second) -> first));
        names.replaceAll(name -> byName.getOrDefault(name.name(), name));
        showTerms(details.newTerms());
    }

    public void showDetailsError(String message) {
        message(null, Texts.get("dialog.details.failed"), message);
    }

    /** The tokens used for this suggestion. Replaced with the total once the reasons arrive. */
    public void showUsage(TokenUsage total) {
        long sum = total.input() + total.cached() + total.output();
        usage.setText(sum == 0 ? Texts.get("tokens.this", total.text())
                : Texts.get(total.unknown() == 0 ? "tokens.total" : "tokens.least", "%,d".formatted(sum)));
        usage.setToolTipText("<html>" + Texts.get("tokens.this", total.text()) + "<br>" + Texts.get("tokens.hint") + "</html>");
    }

    private void showTerms(List<Suggestion.NewTerm> newTerms) {
        newTerms.forEach(term -> rows.add(new Row(term)));
        termModel.fireTableDataChanged();
        message(null, Texts.get(newTerms.isEmpty() ? "dialog.no.terms" : "dialog.new.terms"), null);
        namesChanged();
    }

    private void message(@Nullable Icon icon, String text, @Nullable String tooltip) {
        termMessage.setIcon(icon);
        termMessage.setText(text);
        termMessage.setToolTipText(tooltip);
    }

    /** Redraws only the related terms and the hint, keeping the selected name. */
    private void namesChanged() {
        if (!names.isEmpty()) nameModel.fireTableRowsUpdated(0, names.size() - 1);
        showMismatch();
        termTable.repaint();
    }

    /** Saving directly in a Swing event cannot get the write lock, so it is postponed once. */
    private void addLater(Row row) {
        if (termTable.isEditing()) termTable.getCellEditor().stopCellEditing();
        ApplicationManager.getApplication().invokeLater(() -> add(row), ModalityState.stateForComponent(termTable),
                ignored -> isDisposed());
    }

    /** If saving fails, the edited values stay and the button can be pressed again. */
    private void add(Row row) {
        if (row.added) return;
        Term term = term(row);
        if (term.word().isBlank() || term.code().isBlank()) {
            message(AllIcons.General.Error, Texts.get("dialog.incomplete", glossary.title(GlossaryMarkdown.TERM),
                    glossary.title(GlossaryMarkdown.CODE)), null);
            return;
        }
        // Keep the same term from being added again while it is being saved to the source
        row.added = true;
        boolean saved = false;
        try {
            glossary.add(List.of(term));
            saved = true;
            message(AllIcons.General.InspectionsOK, Texts.get("suggest.added", term.word()), null);
        } catch (IOException e) {
            message(AllIcons.General.Error, e.getMessage(), e.getMessage());
        } finally {
            // Canceling while the source is read ends here too, without an IOException
            row.added = saved;
            termModel.fireTableRowsUpdated(0, rows.size() - 1);
            namesChanged();
        }
    }

    private Term term(Row row) {
        return Term.of(columns.contains(GlossaryMarkdown.TYPE) ? row.values.get(GlossaryMarkdown.TYPE) : "",
                row.values.get(GlossaryMarkdown.TERM), row.values.get(GlossaryMarkdown.CODE), row.values.get(GlossaryMarkdown.DESCRIPTION));
    }

    /** The new terms a name is based on. The name itself is checked too, because the AI can leave a term out. */
    private List<Row> rowsOf(@Nullable Suggestion.Name name) {
        if (name == null) return List.of();
        List<Term> found = NameTerms.in(name.name(), rows.stream().map(this::term).toList());
        return rows.stream().filter(row -> listed(name, row) || found.contains(term(row))).toList();
    }

    private static boolean listed(Suggestion.Name name, Row row) {
        return name.terms().stream().anyMatch(word -> word.equals(row.proposal.word()) || word.equalsIgnoreCase(row.proposal.code()));
    }

    private static String key(String word) {
        return word.toLowerCase(Locale.ROOT);
    }

    /** The words to show for a name: terms in the glossary or in the table below, whether or not the AI listed them. */
    private List<String> wordsOf(Suggestion.Name name) {
        Set<String> words = new LinkedHashSet<>();
        for (String word : name.terms()) {
            if (proposed(word) != null) words.add(word);
            else if (known.containsKey(key(word))) words.add(known.get(key(word)));
        }
        rowsOf(name).forEach(row -> words.add(row.proposal.word()));
        return List.copyOf(words);
    }

    /**
     * If the selected name spells a term differently, the glossary and the code would disagree as soon as it is added.
     */
    private @Nullable Row mismatched() {
        Suggestion.Name name = selected();
        return rowsOf(name).stream().filter(row -> !term(row).code().isBlank() && !NameTerms.uses(name.name(), term(row))).findFirst()
                .orElse(null);
    }

    private void showMismatch() {
        Row row = mismatched();
        Suggestion.Name name = selected();
        // Reserve the space so that the dialog does not move with each selected name
        mismatch.setIcon(row == null ? null : AllIcons.General.Warning);
        mismatch.setText(row == null ? " " : Texts.get("dialog.mismatch", name.name(), term(row).code()));
        String common = row == null || row.added ? "" : NameTerms.common(name.name(), term(row).code());
        align.setText(Texts.get("dialog.align", common));
        align.setVisible(!common.isEmpty());
    }

    private void align() {
        if (termTable.isEditing()) termTable.getCellEditor().stopCellEditing();
        Row row = mismatched();
        if (row == null || row.added) return;
        String common = NameTerms.common(selected().name(), term(row).code());
        if (!common.isEmpty()) row.values.put(GlossaryMarkdown.CODE, common);
        termModel.fireTableRowsUpdated(0, rows.size() - 1);
        showMismatch();
    }

    @Override
    public JComponent getPreferredFocusedComponent() {
        return nameTable;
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

    private @Nullable Suggestion.Name selected() {
        int row = nameTable.getSelectedRow();
        return row < 0 || row >= names.size() ? null : names.get(row);
    }

    public @Nullable String selectedName() {
        Suggestion.Name name = selected();
        return name == null ? null : name.name();
    }

    /**
     * Terms used in the selected name that were not added yet. English names follow the spelling actually used in the
     * code.
     */
    public List<Term> missingTerms() {
        Suggestion.Name name = selected();
        List<Term> result = new ArrayList<>();
        for (Row row : rowsOf(name)) {
            Term term = term(row);
            if (row.added || term.word().isBlank() || term.code().isBlank()) continue;
            if (!NameTerms.uses(name.name(), term)) {
                String common = NameTerms.common(name.name(), term.code());
                if (common.isEmpty()) continue;
                term = Term.of(term.get(GlossaryMarkdown.TYPE), term.word(), common, term.description());
            }
            result.add(term);
        }
        return result;
    }

    private final class NameModel extends AbstractTableModel {
        @Override
        public int getRowCount() {
            return names.size();
        }

        @Override
        public int getColumnCount() {
            return 3;
        }

        @Override
        public String getColumnName(int column) {
            return Texts.get(List.of("dialog.column.name", "dialog.column.terms", "dialog.column.reason").get(column));
        }

        /**
         * Does not take the AI's word for the related terms but checks them against the glossary and the table below.
         */
        @Override
        public Object getValueAt(int row, int column) {
            Suggestion.Name name = names.get(row);
            return switch (column) {
                case 0 -> name.name();
                case 1 -> wordsOf(name).stream()
                        .map(word -> isNew(word) ? "+" + shown(word) : shown(word)).collect(Collectors.joining(", "));
                default -> name.reason();
            };
        }
    }

    private @Nullable Row proposed(String word) {
        return rows.stream().filter(row -> row.proposal.word().equals(word)).findFirst().orElse(null);
    }

    private boolean isNew(String word) {
        Row row = proposed(word);
        return row != null && !row.added;
    }

    /** If the user edited the term, shows the edited word. */
    private String shown(String word) {
        Row row = proposed(word);
        return row == null ? word : row.values.get(GlossaryMarkdown.TERM);
    }

    private final class TermModel extends AbstractTableModel {
        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return columns == null ? 0 : columns.size() + 1;
        }

        @Override
        public String getColumnName(int column) {
            return column == columns.size() ? "" : glossary.title(columns.get(column));
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return column < columns.size() && !rows.get(row).added;
        }

        @Override
        public Object getValueAt(int row, int column) {
            if (column == columns.size()) return Texts.get(rows.get(row).added ? "dialog.added" : "dialog.add");
            return rows.get(row).values.get(columns.get(column));
        }

        @Override
        public void setValueAt(Object value, int row, int column) {
            // Drop edits that end during saving, because they differ from what is being saved
            if (!isCellEditable(row, column)) return;
            rows.get(row).values.put(columns.get(column), value == null ? "" : value.toString().strip());
            fireTableRowsUpdated(row, row);
            namesChanged();
        }
    }

    private final class NameRenderer extends ColoredTableCellRenderer {
        /** The width left in the cell. */
        private int room;

        @Override
        protected void customizeCellRenderer(@NotNull JTable table, @Nullable Object value, boolean selected, boolean hasFocus, int row,
                int column) {
            // This table selects rows, not cells
            setBorder(JBUI.Borders.empty(0, 6));
            setToolTipText(null);
            room = table.getColumnModel().getColumn(column).getWidth() - getInsets().left - getInsets().right
                    - getIpad().left - getIpad().right;
            if (column == 0) {
                fit(table, String.valueOf(value), SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES, true, String.valueOf(value));
                return;
            }
            List<String> words = wordsOf(names.get(row));
            for (int i = 0; i < words.size(); i++) {
                String word = words.get(i);
                SimpleTextAttributes style = isNew(word) ? NEW : SimpleTextAttributes.REGULAR_ATTRIBUTES;
                if (i > 0 && !fit(table, ", ", SimpleTextAttributes.REGULAR_ATTRIBUTES, false, String.valueOf(value))) return;
                if (!fit(table, isNew(word) ? "+" + shown(word) : shown(word), style, i == words.size() - 1, String.valueOf(value))) return;
            }
        }

        /** This renderer cuts text off without a sign. Ends it with … instead, and shows {@code all} on hover. */
        private boolean fit(JTable table, String text, SimpleTextAttributes style, boolean last, String all) {
            FontMetrics metrics = table.getFontMetrics(table.getFont().deriveFont(style.getFontStyle()));
            int width = metrics.stringWidth(text), dots = metrics.stringWidth("…");
            if (width + (last ? 0 : dots) <= room) {
                append(text, style);
                room -= width;
                return true;
            }
            int end = text.length();
            while (end > 0 && metrics.stringWidth(text.substring(0, end)) + dots > room) end--;
            append(text.substring(0, end).stripTrailing() + "…", style);
            setToolTipText(all);
            return false;
        }
    }

    /** Grays out terms the selected name does not use. They stay in place and can still be edited and added. */
    private final class TermRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focused, int row, int column) {
            super.getTableCellRendererComponent(table, value, selected, focused, row, column);
            boolean used = rowsOf(selected()).contains(rows.get(row));
            // Gray text is hard to read on the selection color
            setForeground(used || selected ? RenderingUtil.getForeground(table, selected) : NamedColorUtil.getInactiveTextColor());
            setToolTipText(used ? null : Texts.get("dialog.unused"));
            return this;
        }
    }

    /** A button drawn in a table cell. The table handles the clicks. */
    private static final class AddButton extends JButton implements TableCellRenderer {
        AddButton() {
            super(Texts.get("dialog.add"));
        }

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focused, int row, int column) {
            setText(String.valueOf(value));
            setEnabled(table.getModel().isCellEditable(row, 0));
            return this;
        }
    }
}
