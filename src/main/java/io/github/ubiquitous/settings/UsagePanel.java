package io.github.ubiquitous.settings;

import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.Messages;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.panels.HorizontalLayout;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.JBUI;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.ai.Provider;
import io.github.ubiquitous.ai.TokenUsage;
import io.github.ubiquitous.ai.UsageLog;

import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.event.ActionListener;
import java.time.LocalDate;
import java.util.List;

/** 기능별 토큰 사용량. 설정값이 아니므로 Apply와 상관없이 바로 보여 주고 지운다. */
final class UsagePanel extends JPanel {

    private final ComboBox<String> period = new ComboBox<>(new String[]{Texts.get("tokens.today"), Texts.get("tokens.month", UsageLog.DAYS)});
    private final DefaultTableModel model = new DefaultTableModel(new Object[]{Texts.get("tokens.feature"), Texts.get("tokens.calls"),
            Texts.get("tokens.input"), Texts.get("tokens.cache"), Texts.get("tokens.output")}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JBLabel unknown = new JBLabel();

    UsagePanel() {
        super(new BorderLayout(0, JBUI.scale(4)));
        JPanel top = new JPanel(new HorizontalLayout(JBUI.scale(8)));
        top.add(new JBLabel(Texts.get("tokens.title")));
        top.add(period);
        top.add(new ActionLink(Texts.get("tokens.clear"), (ActionListener) event -> clear()));
        period.addActionListener(event -> refresh());
        JBTable table = new JBTable(model);
        table.setVisibleRowCount(5);
        table.getEmptyText().setText(Texts.get("tokens.empty"));
        DefaultTableCellRenderer right = new DefaultTableCellRenderer();
        right.setHorizontalAlignment(SwingConstants.RIGHT);
        for (int i = 1; i < table.getColumnCount(); i++) table.getColumnModel().getColumn(i).setCellRenderer(right);
        table.getColumnModel().getColumn(0).setPreferredWidth(JBUI.scale(220));
        unknown.setForeground(JBUI.CurrentTheme.ContextHelp.FOREGROUND);
        add(top, BorderLayout.NORTH);
        add(new JBScrollPane(table), BorderLayout.CENTER);
        add(unknown, BorderLayout.SOUTH);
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
        unknown.setText(sum.unknown() == 0 ? " " : Texts.get("tokens.unknown.calls", sum.unknown()));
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
