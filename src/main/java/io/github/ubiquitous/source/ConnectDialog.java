package io.github.ubiquitous.source;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBUI;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.exchange.ImportPlan;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import org.jetbrains.annotations.Nullable;

import javax.swing.Action;
import javax.swing.JComponent;
import javax.swing.JTextArea;
import javax.swing.table.DefaultTableModel;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * Before a source is linked, shows the terms that would disappear from the file and asks whether to upload the terms
 * that are only in the file.
 */
public final class ConnectDialog extends DialogWrapper {

    public enum Answer { UPLOAD, CONNECT, CANCEL }

    private static @Nullable Function<String, Answer> answer;

    private final SourceDiff diff;
    private final String message;
    private final DefaultTableModel model;

    private ConnectDialog(Project project, GlossarySource source, SourceDiff diff, UnaryOperator<String> titles) {
        super(project);
        this.diff = diff;
        message = message(source, diff);
        model = new DefaultTableModel(rows(diff, titles), new Object[]{Texts.get("connect.kind"), titles.apply(GlossaryMarkdown.TERM),
                Texts.get("connect.file"), source.name()}) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        setTitle(Texts.get("connect.title", source.name()));
        setOKButtonText(diff.added().isEmpty() ? Texts.get("connect.ok") : Texts.get("connect.upload", diff.added().size()));
        setCancelButtonText(Texts.get("button.cancel"));
        init();
    }

    /** {@code titles} converts column names to the titles shown. Call this on the EDT. */
    static Answer ask(Project project, GlossarySource source, SourceDiff diff, UnaryOperator<String> titles) {
        if (answer != null) return answer.apply(message(source, diff));
        ConnectDialog dialog = new ConnectDialog(project, source, diff, titles);
        dialog.show();
        if (dialog.getExitCode() == NEXT_USER_EXIT_CODE) return Answer.CONNECT;
        if (dialog.getExitCode() != OK_EXIT_CODE) return Answer.CANCEL;
        return diff.added().isEmpty() ? Answer.CONNECT : Answer.UPLOAD;
    }

    /** Answers without opening a window in tests. The function receives the message. */
    public static void answerForTest(@Nullable Function<String, Answer> function) {
        answer = function;
    }

    private static String message(GlossarySource source, SourceDiff diff) {
        List<String> lines = new ArrayList<>();
        if (!diff.added().isEmpty()) lines.add(Texts.get("connect.added", diff.added().size(), source.name()));
        if (!diff.newColumns().isEmpty()) lines.add(Texts.get("connect.columns", source.name(), String.join(", ", diff.newColumns())));
        if (!diff.changed().isEmpty()) lines.add(Texts.get("connect.changed", diff.changed().size(), source.name()));
        if (diff.unread() > 0) lines.add(Texts.get("connect.unread", diff.unread()));
        return String.join("\n", lines);
    }

    private static Object[][] rows(SourceDiff diff, UnaryOperator<String> titles) {
        List<Object[]> rows = new ArrayList<>();
        for (ImportPlan.Row row : diff.added()) rows.add(new Object[]{Texts.get("connect.only.file"), row.term().word(),
                row.term().code(), ""});
        for (ImportPlan.Row row : diff.changed()) {
            // When it is unclear which term a row matches, show why it could not be compared
            if (row.changes().isEmpty()) rows.add(new Object[]{Texts.get("connect.different"), row.term().word(), row.term().code(),
                    row.reason()});
            row.changes().forEach((column, value) -> rows.add(new Object[]{Texts.get("connect.different"), row.term().word(),
                    titles.apply(column) + ": " + GlossaryMarkdown.oneLine(value),
                    blank(GlossaryMarkdown.oneLine(row.existing().get(column)))}));
        }
        return rows.toArray(Object[][]::new);
    }

    private static String blank(String text) {
        return text.isEmpty() ? Texts.get("import.blank") : text;
    }

    @Override
    protected Action[] createActions() {
        if (diff.added().isEmpty()) return super.createActions();
        return new Action[]{getOKAction(), new DialogWrapperExitAction(Texts.get("connect.anyway"), NEXT_USER_EXIT_CODE),
                getCancelAction()};
    }

    @Override
    protected JComponent createCenterPanel() {
        JTextArea text = new JTextArea(message);
        text.setEditable(false);
        text.setFocusable(false);
        text.setOpaque(false);
        text.setFont(JBUI.Fonts.label());
        FormBuilder form = FormBuilder.createFormBuilder().addComponent(text);
        if (model.getRowCount() == 0) return form.getPanel();
        JBTable table = new JBTable(model);
        int[] widths = {90, 130, 230, 230};
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(JBUI.scale(widths[i]));
        JBScrollPane scroll = new JBScrollPane(table);
        scroll.setPreferredSize(JBUI.size(680, 240));
        return form.addComponentFillVertically(scroll, 8).getPanel();
    }
}
