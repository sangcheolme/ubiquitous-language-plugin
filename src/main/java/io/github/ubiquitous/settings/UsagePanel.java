package io.github.ubiquitous.settings;

import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.Messages;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.JBUI;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.ai.Provider;
import io.github.ubiquitous.ai.TokenUsage;
import io.github.ubiquitous.ai.UsageLog;
import io.github.ubiquitous.ui.Hint;

import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableCellRenderer;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.time.LocalDate;
import java.util.List;

/** Token usage by feature. It is not a setting, so it is shown and cleared at once, without Apply. */
final class UsagePanel extends JPanel {

    private static final int WIDTH = 380;

    private final ComboBox<String> period = new ComboBox<>(new String[]{Texts.get("tokens.today"),
            Texts.get("tokens.month", UsageLog.DAYS)});
    private final DefaultTableModel model = new DefaultTableModel(new Object[]{Texts.get("tokens.feature"), Texts.get("tokens.calls"),
            Texts.get("tokens.input"), Texts.get("tokens.cache"), Texts.get("tokens.output")}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JBTable table = new JBTable(model);
    private final Hint hint = new Hint("", WIDTH);

    UsagePanel() {
        super(new BorderLayout());
        period.addActionListener(event -> refresh());
        table.getEmptyText().setText(Texts.get("tokens.empty"));
        DefaultTableCellRenderer right = new DefaultTableCellRenderer();
        right.setHorizontalAlignment(SwingConstants.RIGHT);
        for (int i = 1; i < table.getColumnCount(); i++) table.getColumnModel().getColumn(i).setCellRenderer(right);
        // Start small to fit a narrow settings window, and share the remaining width in proportion
        for (int i = 0; i < table.getColumnCount(); i++)
            table.getColumnModel().getColumn(i).setPreferredWidth(JBUI.scale(i == 0 ? 140 : 60));
        // Align the titles of numbers to the right, like the numbers
        TableCellRenderer header = table.getTableHeader().getDefaultRenderer();
        table.getTableHeader().setDefaultRenderer((owner, value, selected, focused, row, column) -> {
            Component cell = header.getTableCellRendererComponent(owner, value, selected, focused, row, column);
            if (cell instanceof JLabel label) label.setHorizontalAlignment(column == 0 ? SwingConstants.LEFT : SwingConstants.RIGHT);
            return cell;
        });
        add(SettingsLayout.panel(panel -> {
            SettingsLayout.row(panel, Texts.get("tokens.period"), row -> {
                row.cell(period);
                row.button(Texts.get("tokens.clear"), SettingsLayout.unit(event -> clear()));
            });
            panel.row((JLabel) null, SettingsLayout.unit(row -> SettingsLayout.fill(row.cell(new JBScrollPane(table)))));
            panel.row((JLabel) null, SettingsLayout.unit(row -> SettingsLayout.fill(row.cell(hint))));
        }), BorderLayout.CENTER);
        refresh();
    }

    void refresh() {
        List<UsageLog.Total> totals = UsageLog.getInstance().totals(LocalDate.now(), period.getSelectedIndex() == 0 ? 1 : UsageLog.DAYS);
        model.setRowCount(0);
        int calls = 0;
        TokenUsage sum = TokenUsage.NONE;
        for (UsageLog.Total total : totals) {
            add(total.feature() + (total.provider() == Provider.CLAUDE ? "" : " (" + total.provider() + ")"), total.calls(), total.usage());
            calls += total.calls();
            sum = sum.plus(total.usage());
        }
        if (totals.size() > 1) add(Texts.get("tokens.sum"), calls, sum);
        hint.setText((sum.unknown() == 0 ? "" : Texts.get("tokens.unknown.calls", sum.unknown()) + "\n") + Texts.get("tokens.note"));
        int rows = Math.max(1, model.getRowCount());
        table.setPreferredScrollableViewportSize(new Dimension(JBUI.scale(WIDTH), rows * table.getRowHeight()));
        revalidate();
    }

    private void add(String name, int calls, TokenUsage usage) {
        model.addRow(new Object[]{name, number(calls), number(usage.input()), number(usage.cached()), number(usage.output())});
    }

    private static String number(long value) {
        return "%,d".formatted(value);
    }

    private void clear() {
        if (Messages.showOkCancelDialog(this, Texts.get("tokens.clear.question"), Texts.get("tokens.clear"),
                Texts.get("tokens.clear"), Texts.get("panel.cancel"), Messages.getQuestionIcon()) != Messages.OK) return;
        UsageLog.getInstance().clear();
        refresh();
    }
}
