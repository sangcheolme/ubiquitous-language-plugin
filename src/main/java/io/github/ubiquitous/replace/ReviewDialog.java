package io.github.ubiquitous.replace;

import io.github.ubiquitous.Texts;
import com.intellij.diff.DiffContentFactory;
import com.intellij.diff.DiffManager;
import com.intellij.diff.DiffRequestPanel;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.ui.CheckBoxList;
import com.intellij.ui.OnePixelSplitter;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.util.ui.JBUI;

import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.ListSelectionModel;
import java.awt.BorderLayout;
import java.util.ArrayList;
import java.util.List;

/** Compares what the AI edited, file by file, and lets the user choose the files to apply. */
final class ReviewDialog extends DialogWrapper {

    private final Project project;
    private final ProjectCopy.Result result;
    private final CheckBoxList<ProjectCopy.Change> files = new CheckBoxList<>();
    private final DiffRequestPanel diff;

    ReviewDialog(Project project, ProjectCopy.Result result) {
        super(project);
        this.project = project;
        this.result = result;
        diff = DiffManager.getInstance().createRequestPanel(project, getDisposable(), null);
        for (ProjectCopy.Change change : result.changes()) {
            files.addItem(change, change.path() + (change.newName() == null ? "" : " → " + change.newName()), true);
        }
        files.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        files.addListSelectionListener(event -> showDiff());
        files.setCheckBoxListListener((index, value) -> setOKActionEnabled(!selected().isEmpty()));
        files.setSelectedIndex(0);
        setTitle(Texts.get("review.title"));
        setOKButtonText(Texts.get("review.apply"));
        setCancelButtonText(Texts.get("button.cancel"));
        init();
    }

    private void showDiff() {
        ProjectCopy.Change change = files.getItemAt(files.getSelectedIndex());
        if (change == null) return;
        DiffContentFactory contents = DiffContentFactory.getInstance();
        diff.setRequest(new SimpleDiffRequest(change.path(),
                contents.create(project, change.before(), change.file().getFileType()),
                contents.create(project, change.after(), change.file().getFileType()), Texts.get("review.before"),
                Texts.get("review.after")));
    }

    List<ProjectCopy.Change> selected() {
        return result.changes().stream().filter(files::isItemSelected).toList();
    }

    @Override
    protected JComponent createCenterPanel() {
        OnePixelSplitter splitter = new OnePixelSplitter(false, 0.3f);
        splitter.setFirstComponent(new JBScrollPane(files));
        splitter.setSecondComponent(diff.getComponent());
        JPanel panel = new JPanel(new BorderLayout(0, JBUI.scale(8)));
        panel.setPreferredSize(JBUI.size(1000, 560));
        panel.add(splitter, BorderLayout.CENTER);
        List<String> notes = notes(result);
        if (!notes.isEmpty()) {
            JBTextArea text = new JBTextArea(String.join("\n", notes));
            text.setEditable(false);
            text.setLineWrap(true);
            text.setCaretPosition(0);
            text.setRows(Math.min(6, notes.size()));
            panel.add(new JBScrollPane(text), BorderLayout.SOUTH);
        }
        return panel;
    }

    /** What the user should check, below the changes. */
    static List<String> notes(ProjectCopy.Result result) {
        List<String> notes = new ArrayList<>();
        if (!result.leftovers().isEmpty()) {
            notes.add(Texts.get("review.left"));
            result.leftovers().forEach(line -> notes.add("- " + line));
        }
        if (!result.unsent().isEmpty()) {
            notes.add(Texts.get("review.unsent"));
            result.unsent().forEach(line -> notes.add("- " + line));
        }
        if (!result.skipped().isEmpty()) {
            notes.add(Texts.get("review.kept"));
            result.skipped().forEach(line -> notes.add("- " + line));
        }
        return notes;
    }

    @Override
    protected String getDimensionServiceKey() {
        return "UbiquitousLanguage.ReviewDialog";
    }
}
