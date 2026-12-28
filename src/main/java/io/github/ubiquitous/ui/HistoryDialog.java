package io.github.ubiquitous.ui;

import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.util.ui.JBUI;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.history.GlossaryHistory;
import io.github.ubiquitous.history.TermHistory;
import io.github.ubiquitous.source.SourceLink;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Action;
import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.io.IOException;
import java.util.List;

/** Shows when, by whom and why terms changed. Does not block other windows, so the code can be read alongside. */
public final class HistoryDialog extends DialogWrapper {

    private final List<TermHistory.Change> all;
    private final String note;
    private final int id;
    private final JBCheckBox only;
    private final HistoryView view;

    private HistoryDialog(Project project, List<TermHistory.Change> all, @Nullable Term term, int id, String note) {
        super(project, null, false, IdeModalityType.MODELESS);
        this.all = all;
        this.view = new HistoryView(project, true);
        this.id = id;
        this.note = note;
        this.only = term == null ? null : new JBCheckBox(Texts.get("history.only", term.word()), true);
        setTitle(Texts.get("history.title"));
        setOKButtonText(Texts.get("history.close"));
        init();
        filter();
    }

    /** With {@code term}, shows only the history of that term at first. */
    static void open(Project project, @Nullable Term term) {
        GlossaryService glossary = GlossaryService.getInstance(project);
        try {
            GlossaryHistory history = ProgressManager.getInstance().runProcessWithProgressSynchronously(
                    (ThrowableComputable<GlossaryHistory, IOException>) () ->
                            GlossaryHistory.read(project, null, ProgressManager.getInstance().getProgressIndicator()),
                    Texts.get("history.reading"), true, project);
            if (!history.committed()) throw new IOException(Texts.get("history.empty"));
            SourceLink link = glossary.link();
            int id = term == null ? -1 : history.terms().stream().map(Term::line).toList().indexOf(term.line());
            new HistoryDialog(project, history.changes(), id < 0 ? null : term, id,
                    history.note(link == null ? null : GlossaryPanel.sourceName(link))).show();
        } catch (IOException e) {
            Messages.showInfoMessage(project, e.getMessage(), Texts.get("history.title"));
        }
    }

    private void filter() {
        view.show(only != null && only.isSelected() ? all.stream().filter(change -> change.id() == id).toList() : all, note);
    }

    @Override
    protected @NotNull JComponent createCenterPanel() {
        JPanel panel = new JPanel(new BorderLayout(0, JBUI.scale(8)));
        if (only != null) {
            only.addActionListener(event -> filter());
            panel.add(only, BorderLayout.NORTH);
        }
        panel.add(view, BorderLayout.CENTER);
        panel.setPreferredSize(JBUI.size(960, 480));
        return panel;
    }

    @Override
    protected Action @NotNull [] createActions() {
        return new Action[]{getOKAction()};
    }

    @Override
    protected @NotNull String getDimensionServiceKey() {
        return "UbiquitousLanguage.HistoryDialog";
    }
}
